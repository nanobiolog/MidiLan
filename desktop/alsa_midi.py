"""Zero-dependency ALSA Sequencer MIDI output wrapper using ctypes + libasound.so.2."""

import ctypes
import ctypes.util


# ALSA Sequencer constants (from <alsa/seq.h> and <alsa/seq_event.h>)
SND_SEQ_OPEN_OUTPUT = 1
SND_SEQ_PORT_CAP_READ = 1 << 0
SND_SEQ_PORT_CAP_SUBS_READ = 1 << 5
SND_SEQ_PORT_TYPE_MIDI_GENERIC = 1 << 1
SND_SEQ_PORT_TYPE_APPLICATION = 1 << 20

SND_SEQ_ADDRESS_SUBSCRIBERS = 254
SND_SEQ_ADDRESS_UNKNOWN = 253
SND_SEQ_QUEUE_DIRECT = 253
SND_SEQ_EVENT_NONE = 255


class AlsaMidiOut:
    """Creates a virtual ALSA Sequencer MIDI output port visible to Linux DAWs."""

    def __init__(self, client_name: str = "MidiLAN", port_name: str = "MidiLAN Out"):
        lib_path = ctypes.util.find_library("asound") or "libasound.so.2"
        self._lib = ctypes.CDLL(lib_path)
        self._seq = ctypes.c_void_p()
        self._encoder = ctypes.c_void_p()
        self._port = -1
        self._client_id = -1

        self._configure_signatures()
        self._open(client_name, port_name)

    def _configure_signatures(self) -> None:
        c_void_p = ctypes.c_void_p
        c_int = ctypes.c_int
        c_char_p = ctypes.c_char_p
        c_uint = ctypes.c_uint
        c_size_t = ctypes.c_size_t
        c_long = ctypes.c_long

        self._lib.snd_seq_open.argtypes = [ctypes.POINTER(c_void_p), c_char_p, c_int, c_int]
        self._lib.snd_seq_open.restype = c_int

        self._lib.snd_seq_close.argtypes = [c_void_p]
        self._lib.snd_seq_close.restype = c_int

        self._lib.snd_seq_set_client_name.argtypes = [c_void_p, c_char_p]
        self._lib.snd_seq_set_client_name.restype = c_int

        self._lib.snd_seq_client_id.argtypes = [c_void_p]
        self._lib.snd_seq_client_id.restype = c_int

        self._lib.snd_seq_create_simple_port.argtypes = [c_void_p, c_char_p, c_uint, c_uint]
        self._lib.snd_seq_create_simple_port.restype = c_int

        self._lib.snd_seq_delete_simple_port.argtypes = [c_void_p, c_int]
        self._lib.snd_seq_delete_simple_port.restype = c_int

        self._lib.snd_seq_event_output_direct.argtypes = [c_void_p, c_void_p]
        self._lib.snd_seq_event_output_direct.restype = c_int

        self._lib.snd_midi_event_new.argtypes = [c_size_t, ctypes.POINTER(c_void_p)]
        self._lib.snd_midi_event_new.restype = c_int

        self._lib.snd_midi_event_free.argtypes = [c_void_p]
        self._lib.snd_midi_event_free.restype = None

        self._lib.snd_midi_event_no_status.argtypes = [c_void_p, c_int]
        self._lib.snd_midi_event_no_status.restype = None

        self._lib.snd_midi_event_reset_encode.argtypes = [c_void_p]
        self._lib.snd_midi_event_reset_encode.restype = None

        self._lib.snd_midi_event_encode.argtypes = [
            c_void_p,
            ctypes.POINTER(ctypes.c_ubyte),
            c_long,
            c_void_p,
        ]
        self._lib.snd_midi_event_encode.restype = c_long

        self._lib.snd_strerror.argtypes = [c_int]
        self._lib.snd_strerror.restype = c_char_p

    def _check(self, rc: int, action: str) -> None:
        if rc < 0:
            msg = self._lib.snd_strerror(rc).decode("utf-8", errors="replace")
            raise RuntimeError(f"ALSA error during {action}: {msg} ({rc})")

    def _open(self, client_name: str, port_name: str) -> None:
        rc = self._lib.snd_seq_open(ctypes.byref(self._seq), b"default", SND_SEQ_OPEN_OUTPUT, 0)
        self._check(rc, "snd_seq_open")

        rc = self._lib.snd_seq_set_client_name(self._seq, client_name.encode("utf-8"))
        self._check(rc, "snd_seq_set_client_name")

        self._client_id = self._lib.snd_seq_client_id(self._seq)

        caps = SND_SEQ_PORT_CAP_READ | SND_SEQ_PORT_CAP_SUBS_READ
        ptype = SND_SEQ_PORT_TYPE_MIDI_GENERIC | SND_SEQ_PORT_TYPE_APPLICATION
        port = self._lib.snd_seq_create_simple_port(
            self._seq, port_name.encode("utf-8"), caps, ptype
        )
        self._check(port, "snd_seq_create_simple_port")
        self._port = port

        rc = self._lib.snd_midi_event_new(256, ctypes.byref(self._encoder))
        self._check(rc, "snd_midi_event_new")
        self._lib.snd_midi_event_no_status(self._encoder, 1)

    @property
    def alsa_address(self) -> str:
        return f"{self._client_id}:{self._port}"

    def send_raw(self, data: bytes) -> None:
        """Encode raw MIDI bytes into ALSA sequencer event(s) and output directly."""
        if not data or not self._seq or not self._encoder:
            return

        # snd_seq_event_t is 28 bytes on Linux (type=1B, flags=1B, tag=1B, queue=1B, time=8B, src=2B, dest=2B, data=12B)
        # Allocate 64 bytes for extra alignment safety across architectures.
        ev_buf = (ctypes.c_ubyte * 64)()
        buf_ptr = ctypes.cast(ev_buf, ctypes.c_void_p)

        n = len(data)
        c_data = (ctypes.c_ubyte * n).from_buffer_copy(data)
        offset = 0

        while offset < n:
            ctypes.memset(buf_ptr, 0, 64)
            # Set queue = SND_SEQ_QUEUE_DIRECT (byte 3), source.port (byte 13), dest = subscribers (bytes 14..15)
            ev_buf[3] = SND_SEQ_QUEUE_DIRECT
            ev_buf[12] = self._client_id & 0xFF
            ev_buf[13] = self._port & 0xFF
            ev_buf[14] = SND_SEQ_ADDRESS_SUBSCRIBERS
            ev_buf[15] = SND_SEQ_ADDRESS_UNKNOWN

            sub_ptr = ctypes.cast(ctypes.byref(c_data, offset), ctypes.POINTER(ctypes.c_ubyte))
            consumed = self._lib.snd_midi_event_encode(
                self._encoder, sub_ptr, n - offset, buf_ptr
            )
            if consumed <= 0:
                self._lib.snd_midi_event_reset_encode(self._encoder)
                break
            offset += consumed

            # ev_buf[0] is event type; SND_SEQ_EVENT_NONE (255) means incomplete/no event yet
            if ev_buf[0] != SND_SEQ_EVENT_NONE:
                self._lib.snd_seq_event_output_direct(self._seq, buf_ptr)
            elif offset >= n:
                # Reset partial state at datagram boundary so next packet cannot get wedged
                self._lib.snd_midi_event_reset_encode(self._encoder)

    def close(self) -> None:
        if self._encoder:
            self._lib.snd_midi_event_free(self._encoder)
            self._encoder = ctypes.c_void_p()
        if self._seq:
            if self._port >= 0:
                self._lib.snd_seq_delete_simple_port(self._seq, self._port)
                self._port = -1
            self._lib.snd_seq_close(self._seq)
            self._seq = ctypes.c_void_p()

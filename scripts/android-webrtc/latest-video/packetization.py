"""Conservative video payloads for remote-control UDP paths with tunnel overhead.

aiortc 1.14.0 uses 1300-byte codec payloads before RTP extensions, SRTP and IP/UDP
overhead. Keep room for those headers instead of relying on IP fragmentation.
This adapter affects this bridge process only, not the shared installed package.
"""
from importlib.metadata import version

from aiortc.codecs import h264, vpx

RTP_PAYLOAD_MAX = 1000


def install():
    if version('aiortc') != '1.14.0':
        raise RuntimeError('Revalidate packetization adapter before changing aiortc version')
    vpx.PACKET_MAX = RTP_PAYLOAD_MAX
    h264.PACKET_MAX = RTP_PAYLOAD_MAX

import json
import os
import sys

os.environ["YTDLP_NO_PLUGINS"] = "1"
sys.stdout = sys.stderr = open(os.devnull, "w")

yt_dlp = None


class _Quiet:
    def debug(self, message):
        pass

    info = warning = error = debug


def load(update):
    global yt_dlp
    if os.path.isfile(update):
        sys.path.insert(0, update)
        try:
            import yt_dlp
            return
        except Exception:
            sys.path.remove(update)
            for name in [n for n in sys.modules if n.startswith("yt_dlp")]:
                del sys.modules[name]
            os.remove(update)
    import yt_dlp


def version():
    return yt_dlp.version.__version__


def resolve(url, *args):
    options = yt_dlp.parse_options(list(args)).ydl_opts
    options.update(
        quiet=True,
        no_warnings=True,
        logger=_Quiet(),
        socket_timeout=15,
        ignoreerrors=False,
        extract_flat=False,
        playlist_items="1",
    )
    with yt_dlp.YoutubeDL(options) as ydl:
        info = ydl.extract_info(url, download=False) or {}
    while info.get("entries"):
        info = info["entries"][0] or {}
    return json.dumps({key: info[key] for key in ("url", "protocol", "http_headers") if info.get(key)})

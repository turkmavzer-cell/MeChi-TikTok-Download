import base64
import glob
import json
import os
import re
import shutil
import subprocess
import tempfile
import urllib.parse
import urllib.request
from dataclasses import dataclass
from typing import Callable, Optional

import imageio_ffmpeg
import yt_dlp
from PIL import Image

USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

URL_REGEX = re.compile(r"https?://[^\s]+", re.IGNORECASE)
DIRECT_IMAGE_EXT_REGEX = re.compile(r"\.(jpe?g|png|webp)$", re.IGNORECASE)


@dataclass
class ParsedMediaUrl:
    url: str
    platform_name: str
    kind: str  # "VIDEO_OR_AUDIO" or "FREE_IMAGE"


def extract_media_url(text: str) -> Optional[ParsedMediaUrl]:
    matches = URL_REGEX.findall(text or "")
    if not matches:
        return None
    clean = matches[-1].rstrip(".,;)]>\"'")
    parsed = urllib.parse.urlparse(clean)
    host = (parsed.hostname or "").lower().removeprefix("www.").removeprefix("m.")
    path = (parsed.path or "").lower()

    if host.endswith("pixabay.com") and "/videos/" not in path:
        platform, kind = "Pixabay", "FREE_IMAGE"
    elif host.endswith("unsplash.com"):
        platform, kind = "Unsplash", "FREE_IMAGE"
    elif host.endswith("pexels.com") and "/video/" not in path:
        platform, kind = "Pexels", "FREE_IMAGE"
    elif DIRECT_IMAGE_EXT_REGEX.search(path):
        platform, kind = "Görsel", "FREE_IMAGE"
    elif host.endswith("tiktok.com"):
        platform, kind = "TikTok", "VIDEO_OR_AUDIO"
    elif host.endswith("youtube.com") or host == "youtu.be":
        platform, kind = "YouTube", "VIDEO_OR_AUDIO"
    elif host.endswith("instagram.com"):
        platform, kind = "Instagram", "VIDEO_OR_AUDIO"
    elif host == "x.com" or host.endswith(".x.com") or host.endswith("twitter.com"):
        platform, kind = "X (Twitter)", "VIDEO_OR_AUDIO"
    elif host.endswith("facebook.com") or host == "fb.watch":
        platform, kind = "Facebook", "VIDEO_OR_AUDIO"
    elif host.endswith("reddit.com") or host == "redd.it":
        platform, kind = "Reddit", "VIDEO_OR_AUDIO"
    elif host.endswith("pinterest.com") or host == "pin.it":
        platform, kind = "Pinterest", "VIDEO_OR_AUDIO"
    elif host.endswith("vimeo.com"):
        platform, kind = "Vimeo", "VIDEO_OR_AUDIO"
    elif host.endswith("dailymotion.com") or host == "dai.ly":
        platform, kind = "Dailymotion", "VIDEO_OR_AUDIO"
    elif host.endswith("twitch.tv"):
        platform, kind = "Twitch", "VIDEO_OR_AUDIO"
    elif host.endswith("soundcloud.com"):
        platform, kind = "SoundCloud", "VIDEO_OR_AUDIO"
    elif host.endswith("threads.net") or host.endswith("threads.com"):
        platform, kind = "Threads", "VIDEO_OR_AUDIO"
    else:
        platform, kind = "Video / Medya", "VIDEO_OR_AUDIO"

    return ParsedMediaUrl(url=clean, platform_name=platform, kind=kind)


def get_output_dir() -> str:
    out_dir = os.path.join(os.path.expanduser("~"), "Downloads", "MeChiSave")
    os.makedirs(out_dir, exist_ok=True)
    return out_dir


def _unique_dest_path(out_dir: str, filename: str) -> str:
    base, ext = os.path.splitext(filename)
    candidate = os.path.join(out_dir, filename)
    idx = 1
    while os.path.exists(candidate):
        candidate = os.path.join(out_dir, f"{base}_{idx}{ext}")
        idx += 1
    return candidate


def _is_x_url(url: str) -> bool:
    lower = url.lower()
    return any(
        h in lower
        for h in (
            "://x.com/",
            "://www.x.com/",
            "://mobile.x.com/",
            "://twitter.com/",
            "://www.twitter.com/",
            "://mobile.twitter.com/",
        )
    )


def _fetch_text(url: str) -> str:
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": USER_AGENT,
            "Accept-Language": "en-US,en;q=0.9,tr;q=0.8",
        },
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        return resp.read().decode("utf-8", "ignore")


def _download_file(url: str, target: str, referer: str = "") -> str:
    headers = {"User-Agent": USER_AGENT}
    if referer:
        headers["Referer"] = referer
    req = urllib.request.Request(url, headers=headers)
    with urllib.request.urlopen(req, timeout=30) as resp:
        data = resp.read()
        ctype = resp.headers.get("Content-Type", "")
    if not data:
        raise RuntimeError("İndirilen dosya boş.")
    with open(target, "wb") as f:
        f.write(data)
    return ctype


def _resolve_high_res_image(page_url: str, html: str) -> Optional[str]:
    lower = page_url.lower()
    if "pexels.com" in lower:
        m = re.search(
            r"https://images\.pexels\.com/photos/\d+/pexels-photo-\d+\.(?:jpeg|jpg|png)",
            html,
        )
        if m:
            return m.group(0)
    if "unsplash.com" in lower:
        m = re.search(r"https://images\.unsplash\.com/photo-[^\"'\s?]+", html)
        if m:
            return f"{m.group(0)}?q=100"
    if "pixabay.com" in lower:
        m = re.search(r'"contentUrl"\s*:\s*"(https://cdn\.pixabay\.com/photo/[^"]+)"', html)
        if m:
            return m.group(1).replace("\\/", "/")
        m2 = re.search(
            r"https://cdn\.pixabay\.com/photo/[^\"'\s]+(?:_1920|_1280)\.(?:jpg|jpeg|png|webp)",
            html,
        )
        if m2:
            return m2.group(0)

    og = re.search(
        r'<meta[^>]+(?:property|name)=["\'](?:og:image|twitter:image)["\'][^>]+content=["\']([^"\']+)["\']',
        html,
        re.IGNORECASE,
    ) or re.search(
        r'<meta[^>]+content=["\']([^"\']+)["\'][^>]+(?:property|name)=["\'](?:og:image|twitter:image)["\']',
        html,
        re.IGNORECASE,
    )
    if og:
        u = og.group(1).replace("&amp;", "&")
        if "pixabay.com" in lower:
            u = u.replace("_640.", "_1280.")
        return u
    return None


def _download_x_syndication(
    url: str, tmp_dir: str, want_mp3: bool, ffmpeg_exe: str, progress_cb: Callable[[int, str], None], audio_bitrate: str = "320k"
) -> tuple[str, str]:
    m = re.search(r"/status/(\d+)", url)
    if not m:
        raise RuntimeError("X bağlantısında gönderi kimliği (/status/...) bulunamadı.")
    tweet_id = m.group(1)
    progress_cb(30, "X medyası alınıyor...")
    raw_json = _fetch_text(f"https://cdn.syndication.twimg.com/tweet-result?id={tweet_id}&token=1")
    root = json.loads(raw_json)

    best_url = None
    best_br = -1
    photo_url = None
    for item in root.get("mediaDetails", []) or []:
        variants = (item.get("video_info") or {}).get("variants") or []
        if variants:
            for v in variants:
                if v.get("content_type") == "video/mp4" and str(v.get("url", "")).startswith("http"):
                    br = int(v.get("bitrate", 0) or 0)
                    if br >= best_br:
                        best_br = br
                        best_url = v["url"]
        elif not photo_url and item.get("type") == "photo":
            pu = str(item.get("media_url_https", ""))
            if pu.startswith("http"):
                photo_url = f"{pu}?name=orig"

    if not photo_url:
        photos = root.get("photos") or []
        if photos and str(photos[0].get("url", "")).startswith("http"):
            photo_url = photos[0]["url"]

    if not best_url:
        for v in (root.get("video") or {}).get("variants") or []:
            src = str(v.get("src", ""))
            if src.startswith("http") and (v.get("type") == "video/mp4" or ".mp4" in src):
                best_url = src
                break

    if not best_url and photo_url:
        if want_mp3:
            raise RuntimeError("Bu X gönderisinde ses/video yok, yalnızca görsel var.")
        progress_cb(55, "X görseli indiriliyor...")
        img_path = os.path.join(tmp_dir, f"x_{tweet_id}.jpg")
        _download_file(photo_url, img_path, referer="https://x.com/")
        return img_path, "IMG"

    if not best_url:
        raise RuntimeError("Bu X gönderisinden medya alınamadı (giriş gerektiren veya hassas içerik olabilir).")

    progress_cb(55, "X videosu indiriliyor...")
    mp4_path = os.path.join(tmp_dir, f"x_{tweet_id}.mp4")
    _download_file(best_url, mp4_path, referer="https://x.com/")
    if not want_mp3:
        return mp4_path, "MP4"

    progress_cb(78, "MP3 ses çıkarılıyor...")
    mp3_path = os.path.join(tmp_dir, f"x_{tweet_id}.mp3")
    subprocess.run(
        [ffmpeg_exe, "-y", "-i", mp4_path, "-vn", "-c:a", "libmp3lame", "-b:a", audio_bitrate, mp3_path],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    return mp3_path, "MP3"


def _download_tiktok_photo_mode(
    photo_url: str, tmp_dir: str, want_mp3: bool, ffmpeg_exe: str, progress_cb: Callable[[int, str], None]
) -> str:
    video_url = photo_url.replace("/photo/", "/video/")
    progress_cb(20, "Photo Mode ses indiriliyor...")
    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "outtmpl": os.path.join(tmp_dir, "audio.%(ext)s"),
        "ffmpeg_location": ffmpeg_exe,
    }
    if want_mp3:
        ydl_opts["postprocessors"] = [{"key": "FFmpegExtractAudio", "preferredcodec": "mp3", "preferredquality": "0"}]
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        ydl.download([video_url])

    audio_files = glob.glob(os.path.join(tmp_dir, "audio.*"))
    if not audio_files:
        raise RuntimeError("Photo Mode ses dosyası indirilemedi.")
    audio_path = audio_files[0]
    if want_mp3:
        return audio_path

    progress_cb(50, "Photo Mode görseli alınıyor...")
    proc = subprocess.run(
        ["yt-dlp", "--simulate", "--dump-pages", video_url],
        capture_output=True,
        text=True,
    )
    out = proc.stdout + "\n" + proc.stderr
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    img_urls = []
    for i, l in enumerate(lines):
        if "Dumping request" in l and i + 1 < len(lines):
            try:
                raw = base64.b64decode(lines[i + 1]).decode("utf-8", "ignore")
            except Exception:
                continue
            m = re.search(r'<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__"[^>]*>(.*?)</script>', raw)
            if m:
                d = json.loads(m.group(1))
                imgs = (
                    d.get("__DEFAULT_SCOPE__", {})
                    .get("webapp.video-detail", {})
                    .get("itemInfo", {})
                    .get("itemStruct", {})
                    .get("imagePost", {})
                    .get("images", [])
                )
                if imgs:
                    img_urls = imgs[0].get("imageURL", {}).get("urlList", [])
                    break

    if not img_urls:
        raise RuntimeError("Photo Mode görsel bağlantısı bulunamadı.")

    raw_img = os.path.join(tmp_dir, "slide.img")
    for u in img_urls:
        try:
            _download_file(u, raw_img, referer="https://www.tiktok.com/")
            break
        except Exception:
            continue

    png_img = os.path.join(tmp_dir, "slide.png")
    with Image.open(raw_img) as im:
        im.convert("RGB").save(png_img, "PNG")

    progress_cb(75, "Video birleştiriliyor...")
    m_id = re.search(r"/(?:photo|video)/(\d+)", photo_url)
    post_id = m_id.group(1) if m_id else "photo"
    out_mp4 = os.path.join(tmp_dir, f"tiktok_photo_{post_id}.mp4")
    subprocess.run(
        [
            ffmpeg_exe,
            "-y",
            "-loop",
            "1",
            "-framerate",
            "1",
            "-i",
            png_img,
            "-i",
            audio_path,
            "-c:v",
            "libx264",
            "-tune",
            "stillimage",
            "-pix_fmt",
            "yuv420p",
            "-vf",
            "scale=trunc(iw/2)*2:trunc(ih/2)*2",
            "-c:a",
            "aac",
            "-b:a",
            "192k",
            "-shortest",
            "-movflags",
            "+faststart",
            out_mp4,
        ],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    return out_mp4


VIDEO_QUALITY_MAP = {
    "best": "bv*+ba/b",
    "1080": "bv*[height<=1080]+ba/b[height<=1080]/bv*+ba/b",
    "720": "bv*[height<=720]+ba/b[height<=720]/bv*+ba/b",
    "480": "bv*[height<=480]+ba/b[height<=480]/bv*+ba/b",
}


def download_media(
    url: str, fmt: str, progress_cb: Callable[[int, str], None], quality: str = "best"
) -> tuple[str, int, str]:
    ffmpeg_exe = imageio_ffmpeg.get_ffmpeg_exe()
    out_dir = get_output_dir()

    with tempfile.TemporaryDirectory() as tmp_dir:
        progress_cb(5, "Bağlantı çözümleniyor...")

        if fmt == "IMAGE":
            if re.search(r"\.(jpe?g|png|webp)(\?.*)?$", url, re.IGNORECASE):
                img_url = url
            else:
                progress_cb(20, "Yüksek çözünürlüklü görsel aranıyor...")
                html = _fetch_text(url)
                img_url = _resolve_high_res_image(url, html)
                if not img_url:
                    raise RuntimeError("Bu sayfadan yüksek çözünürlüklü görsel alınamadı.")
            progress_cb(55, "Görsel indiriliyor...")
            tmp_raw = os.path.join(tmp_dir, "dl_img")
            ctype = _download_file(img_url, tmp_raw, referer=url)
            ext = "png" if ("png" in ctype.lower() or ".png" in img_url.lower()) else ("webp" if ("webp" in ctype.lower() or ".webp" in img_url.lower()) else "jpg")
            dest = _unique_dest_path(out_dir, f"mechi_img.{ext}")
            shutil.copy2(tmp_raw, dest)
            progress_cb(100, "İndirme tamamlandı")
            return dest, os.path.getsize(dest), "IMG"

        want_mp3 = fmt == "MP3"
        src_file = None

        def _hook(d):
            if d.get("status") == "downloading":
                total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
                downloaded = d.get("downloaded_bytes") or 0
                if total > 0:
                    pct = int((downloaded / total) * 85) + 5
                    progress_cb(min(pct, 90), f"İndiriliyor... %{min(pct, 90)}")

        ydl_opts = {
            "quiet": True,
            "no_warnings": True,
            "noplaylist": True,
            "restrictfilenames": True,
            "ffmpeg_location": ffmpeg_exe,
            "outtmpl": os.path.join(tmp_dir, "%(title).50s_%(id)s.%(ext)s"),
            "progress_hooks": [_hook],
        }
        if want_mp3:
            audio_q = quality if quality in ("320", "192", "128") else "320"
            ydl_opts["format"] = "ba/b"
            ydl_opts["postprocessors"] = [
                {"key": "FFmpegExtractAudio", "preferredcodec": "mp3", "preferredquality": audio_q}
            ]
        else:
            ydl_opts["format"] = VIDEO_QUALITY_MAP.get(quality, "bv*+ba/b")
            ydl_opts["merge_output_format"] = "mp4"

        try:
            target_url = url.replace("/photo/", "/video/") if "/photo/" in url and want_mp3 else url
            with yt_dlp.YoutubeDL(ydl_opts) as ydl:
                ydl.download([target_url])
        except Exception as exc:
            msg = str(exc)
            m_photo = re.search(r"https?://(?:www\.|m\.)?tiktok\.com/[^\s]+/photo/\d+[^\s]*", msg)
            photo_url = m_photo.group(0) if m_photo else (url if "/photo/" in url else None)
            if photo_url and ("Unsupported URL" in msg or "/photo/" in photo_url):
                src_file = _download_tiktok_photo_mode(photo_url, tmp_dir, want_mp3, ffmpeg_exe, progress_cb)
            elif _is_x_url(url):
                audio_br = f"{quality}k" if quality in ("320", "192", "128") else "320k"
                src_file, x_tag = _download_x_syndication(url, tmp_dir, want_mp3, ffmpeg_exe, progress_cb, audio_br)
                if x_tag == "IMG":
                    dest = _unique_dest_path(out_dir, os.path.basename(src_file))
                    shutil.copy2(src_file, dest)
                    progress_cb(100, "İndirme tamamlandı")
                    return dest, os.path.getsize(dest), "IMG"
            elif not want_mp3 and any(k in msg.lower() for k in ("no video", "there is no video", "unsupported url", "no media")):
                progress_cb(20, "Video bulunamadı, görsel indiriliyor...")
                html = _fetch_text(url)
                img_url = _resolve_high_res_image(url, html)
                if not img_url:
                    raise
                tmp_raw = os.path.join(tmp_dir, "dl_img")
                ctype = _download_file(img_url, tmp_raw, referer=url)
                ext = "png" if ("png" in ctype.lower() or ".png" in img_url.lower()) else ("webp" if ("webp" in ctype.lower() or ".webp" in img_url.lower()) else "jpg")
                dest = _unique_dest_path(out_dir, f"mechi_img.{ext}")
                shutil.copy2(tmp_raw, dest)
                progress_cb(100, "İndirme tamamlandı")
                return dest, os.path.getsize(dest), "IMG"
            else:
                raise

        if not src_file:
            candidates = [
                os.path.join(tmp_dir, f)
                for f in os.listdir(tmp_dir)
                if os.path.isfile(os.path.join(tmp_dir, f)) and not f.endswith(".part")
            ]
            if want_mp3:
                mp3s = [c for c in candidates if c.lower().endswith(".mp3")]
                candidates = mp3s or candidates
            if not candidates:
                raise RuntimeError("İndirilen dosya bulunamadı.")
            src_file = max(candidates, key=os.path.getsize)

        progress_cb(95, "Klasöre kaydediliyor...")
        dest = _unique_dest_path(out_dir, os.path.basename(src_file))
        shutil.copy2(src_file, dest)
        progress_cb(100, "İndirme tamamlandı")
        return dest, os.path.getsize(dest), ("MP3" if want_mp3 else "MP4")

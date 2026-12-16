import base64
import glob
import json
import os
import re
import shutil
import subprocess
import tempfile
import threading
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


class DownloadCancelled(Exception):
    pass


@dataclass
class ParsedMediaUrl:
    url: str
    platform_name: str
    kind: str  # "VIDEO_OR_AUDIO" or "FREE_IMAGE"


def extract_all_media_urls(text: str) -> list[ParsedMediaUrl]:
    seen: set[str] = set()
    results: list[ParsedMediaUrl] = []
    for raw in URL_REGEX.findall(text or ""):
        clean = raw.rstrip(".,;)]>\"'")
        if clean not in seen:
            seen.add(clean)
            results.append(_classify_url(clean))
    return results


def extract_media_url(text: str) -> Optional[ParsedMediaUrl]:
    items = extract_all_media_urls(text)
    return items[-1] if items else None


def is_playlist_url(url: str) -> bool:
    lower = (url or "").lower()
    return "list=" in lower or "/playlist" in lower


def _classify_url(clean: str) -> ParsedMediaUrl:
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


def _is_instagram_url(url: str) -> bool:
    return "instagram.com" in url.lower()


def _download_instagram_photo_post(
    url: str,
    tmp_dir: str,
    ffmpeg_exe: str,
    progress_cb: Callable[[int, str], None],
    cancel_event: Optional[threading.Event] = None,
) -> list[tuple[str, str]]:
    progress_cb(25, "Instagram görseli alınıyor...")
    proc = subprocess.run(
        ["yt-dlp", "--no-update", "--no-playlist", "--simulate", "--dump-pages", url],
        capture_output=True,
        text=True,
    )
    out = proc.stdout + "\n" + proc.stderr
    lines = [l.strip() for l in out.splitlines() if l.strip()]

    img_pat = re.compile(r'"image_versions2"\s*:\s*\{\s*"candidates"\s*:\s*\[\s*\{\s*"url"\s*:\s*"([^"]+)"')
    audio_pat = re.compile(r'"(?:progressive_download_url|fast_start_progressive_download_url)"\s*:\s*"([^"]+)"')

    image_urls: list[str] = []
    audio_url: Optional[str] = None
    for i, l in enumerate(lines):
        if "Dumping request" in l and i + 1 < len(lines):
            try:
                raw = base64.b64decode(lines[i + 1]).decode("utf-8", "ignore")
            except Exception:
                continue
            for m in img_pat.finditer(raw):
                try:
                    u = json.loads(f'"{m.group(1)}"')
                    if u.startswith("http") and u not in image_urls:
                        image_urls.append(u)
                except Exception:
                    continue
            if not audio_url:
                am = audio_pat.search(raw)
                if am:
                    try:
                        au = json.loads(f'"{am.group(1)}"')
                        if au.startswith("http"):
                            audio_url = au
                    except Exception:
                        pass

    if not image_urls:
        raise RuntimeError("Instagram gönderisinden yüksek çözünürlüklü görsel alınamadı.")

    m_id = re.search(r"/(?:p|reel|tv)/([A-Za-z0-9_-]+)", url)
    post_id = m_id.group(1) if m_id else "post"

    downloaded_imgs: list[tuple[str, str]] = []
    for idx, iu in enumerate(image_urls, 1):
        if cancel_event and cancel_event.is_set():
            raise DownloadCancelled("İndirme iptal edildi.")
        progress_cb(35 + int(idx * 35 / len(image_urls)), f"Instagram görseli indiriliyor ({idx}/{len(image_urls)})...")
        raw_img = os.path.join(tmp_dir, f"ig_{post_id}_{idx}.img")
        ctype = _download_file(iu, raw_img, referer="https://www.instagram.com/")
        ext = "png" if ("png" in ctype.lower() or ".png" in iu.lower()) else ("webp" if ("webp" in ctype.lower() or ".webp" in iu.lower()) else "jpg")
        final_img = os.path.join(tmp_dir, f"ig_{post_id}_{idx}.{ext}")
        os.replace(raw_img, final_img)
        downloaded_imgs.append((final_img, "IMG"))

    if audio_url:
        try:
            progress_cb(72, "Müzik indiriliyor ve video oluşturuluyor...")
            audio_path = os.path.join(tmp_dir, f"ig_audio_{post_id}.m4a")
            _download_file(audio_url, audio_path, referer="https://www.instagram.com/")
            png_slides = []
            for idx, (fp, _) in enumerate(downloaded_imgs):
                png_p = os.path.join(tmp_dir, f"ig_slide_{idx:03d}.png")
                with Image.open(fp) as im:
                    im.convert("RGB").save(png_p, "PNG")
                png_slides.append(png_p)
            out_mp4 = os.path.join(tmp_dir, f"ig_{post_id}.mp4")
            if len(png_slides) == 1:
                cmd = [
                    ffmpeg_exe, "-y",
                    "-loop", "1", "-framerate", "1", "-i", png_slides[0],
                    "-i", audio_path,
                    "-c:v", "libx264", "-tune", "stillimage", "-pix_fmt", "yuv420p",
                    "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
                    "-c:a", "aac", "-b:a", "192k", "-shortest", "-movflags", "+faststart",
                    out_mp4,
                ]
            else:
                concat_txt = os.path.join(tmp_dir, "ig_slides.txt")
                with open(concat_txt, "w", encoding="utf-8") as cf:
                    for _ in range(6):
                        for s in png_slides:
                            cf.write(f"file '{s.replace(chr(92), '/')}'\nduration 3\n")
                    cf.write(f"file '{png_slides[-1].replace(chr(92), '/')}'\n")
                cmd = [
                    ffmpeg_exe, "-y",
                    "-f", "concat", "-safe", "0", "-i", concat_txt,
                    "-i", audio_path,
                    "-c:v", "libx264", "-pix_fmt", "yuv420p",
                    "-vf", "scale=1080:-2:force_original_aspect_ratio=decrease,pad=1080:ceil(ih/2)*2:(ow-iw)/2:0:black",
                    "-c:a", "aac", "-b:a", "192k", "-shortest", "-movflags", "+faststart",
                    out_mp4,
                ]
            subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if os.path.exists(out_mp4) and os.path.getsize(out_mp4) > 0:
                return [(out_mp4, "MP4")]
        except Exception:
            pass

    return downloaded_imgs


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


def fetch_preview(url: str) -> Optional[tuple[str, Optional[int], Optional[bytes]]]:
    try:
        ydl_opts = {
            "quiet": True,
            "no_warnings": True,
            "noplaylist": True,
            "skip_download": True,
        }
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            info = ydl.extract_info(url, download=False)
        if not info:
            return None
        title = info.get("title") or info.get("fulltitle") or "Video"
        duration = info.get("duration")
        dur_int = int(duration) if isinstance(duration, (int, float)) and duration > 0 else None
        thumb_bytes = None
        thumb_url = info.get("thumbnail")
        if thumb_url and str(thumb_url).startswith("http"):
            try:
                req = urllib.request.Request(thumb_url, headers={"User-Agent": USER_AGENT})
                with urllib.request.urlopen(req, timeout=8) as r:
                    thumb_bytes = r.read()
            except Exception:
                thumb_bytes = None
        return str(title), dur_int, thumb_bytes
    except Exception:
        return None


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
    url: str,
    tmp_dir: str,
    want_mp3: bool,
    ffmpeg_exe: str,
    progress_cb: Callable[[int, str], None],
    audio_bitrate: str = "320k",
    cancel_event: Optional[threading.Event] = None,
) -> list[tuple[str, str]]:
    m = re.search(r"/status/(\d+)", url)
    if not m:
        raise RuntimeError("X bağlantısında gönderi kimliği (/status/...) bulunamadı.")
    tweet_id = m.group(1)
    progress_cb(30, "X medyası alınıyor...")
    raw_json = _fetch_text(f"https://cdn.syndication.twimg.com/tweet-result?id={tweet_id}&token=1")
    root = json.loads(raw_json)

    best_url = None
    best_br = -1
    photo_urls: list[str] = []
    for item in root.get("mediaDetails", []) or []:
        variants = (item.get("video_info") or {}).get("variants") or []
        if variants:
            for v in variants:
                if v.get("content_type") == "video/mp4" and str(v.get("url", "")).startswith("http"):
                    br = int(v.get("bitrate", 0) or 0)
                    if br >= best_br:
                        best_br = br
                        best_url = v["url"]
        elif item.get("type") == "photo":
            pu = str(item.get("media_url_https", ""))
            if pu.startswith("http") and f"{pu}?name=orig" not in photo_urls:
                photo_urls.append(f"{pu}?name=orig")

    if not photo_urls:
        for p in root.get("photos") or []:
            pu = str(p.get("url", ""))
            if pu.startswith("http") and pu not in photo_urls:
                photo_urls.append(pu)

    if not best_url:
        for v in (root.get("video") or {}).get("variants") or []:
            src = str(v.get("src", ""))
            if src.startswith("http") and (v.get("type") == "video/mp4" or ".mp4" in src):
                best_url = src
                break

    if not best_url and photo_urls:
        if want_mp3:
            raise RuntimeError("Bu X gönderisinde ses/video yok, yalnızca görsel var.")
        out_imgs: list[tuple[str, str]] = []
        for idx, pu in enumerate(photo_urls, 1):
            if cancel_event and cancel_event.is_set():
                raise DownloadCancelled("İndirme iptal edildi.")
            progress_cb(45 + int(idx * 40 / len(photo_urls)), f"X görseli indiriliyor ({idx}/{len(photo_urls)})...")
            img_path = os.path.join(tmp_dir, f"x_{tweet_id}_{idx}.jpg")
            _download_file(pu, img_path, referer="https://x.com/")
            out_imgs.append((img_path, "IMG"))
        return out_imgs

    if not best_url:
        raise RuntimeError("Bu X gönderisinden medya alınamadı (giriş gerektiren veya hassas içerik olabilir).")

    progress_cb(55, "X videosu indiriliyor...")
    mp4_path = os.path.join(tmp_dir, f"x_{tweet_id}.mp4")
    _download_file(best_url, mp4_path, referer="https://x.com/")
    if not want_mp3:
        return [(mp4_path, "MP4")]

    progress_cb(78, "MP3 ses çıkarılıyor...")
    mp3_path = os.path.join(tmp_dir, f"x_{tweet_id}.mp3")
    subprocess.run(
        [ffmpeg_exe, "-y", "-i", mp4_path, "-vn", "-c:a", "libmp3lame", "-b:a", audio_bitrate, mp3_path],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    return [(mp3_path, "MP3")]


def _download_tiktok_photo_mode(
    photo_url: str,
    tmp_dir: str,
    want_mp3: bool,
    ffmpeg_exe: str,
    progress_cb: Callable[[int, str], None],
    cancel_event: Optional[threading.Event] = None,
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
        ydl_opts["postprocessors"] = [{"key": "FFmpegExtractAudio", "preferredcodec": "mp3", "preferredquality": "320"}]
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        ydl.download([video_url])

    audio_files = glob.glob(os.path.join(tmp_dir, "audio.*"))
    if not audio_files:
        raise RuntimeError("Photo Mode ses dosyası indirilemedi.")
    audio_path = audio_files[0]
    if want_mp3:
        return audio_path

    progress_cb(50, "Photo Mode görselleri alınıyor...")
    proc = subprocess.run(
        ["yt-dlp", "--simulate", "--dump-pages", video_url],
        capture_output=True,
        text=True,
    )
    out = proc.stdout + "\n" + proc.stderr
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    slides_urls: list[list[str]] = []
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
                for im_obj in imgs:
                    ul = im_obj.get("imageURL", {}).get("urlList", [])
                    if ul:
                        slides_urls.append(ul)
                if slides_urls:
                    break

    if not slides_urls:
        raise RuntimeError("Photo Mode görsel bağlantısı bulunamadı.")

    png_slides: list[str] = []
    is_multi = len(slides_urls) > 1
    for idx, url_list in enumerate(slides_urls):
        if cancel_event and cancel_event.is_set():
            raise DownloadCancelled("İndirme iptal edildi.")
        progress_cb(50 + int((idx + 1) * 20 / len(slides_urls)), f"Görsel indiriliyor ({idx + 1}/{len(slides_urls)})...")
        raw_img = os.path.join(tmp_dir, f"slide_{idx}.img")
        for u in url_list:
            try:
                _download_file(u, raw_img, referer="https://www.tiktok.com/")
                break
            except Exception:
                continue
        png_img = os.path.join(tmp_dir, f"slide_{idx:03d}.png")
        with Image.open(raw_img) as im:
            im = im.convert("RGB")
            if is_multi:
                canvas = Image.new("RGB", (1080, 1920), (0, 0, 0))
                im.thumbnail((1080, 1920), Image.Resampling.LANCZOS)
                canvas.paste(im, ((1080 - im.width) // 2, (1920 - im.height) // 2))
                canvas.save(png_img, "PNG")
            else:
                w, h = im.size
                if w > 1080:
                    h = int(h * (1080 / w))
                    w = 1080
                w -= w % 2
                h -= h % 2
                im = im.resize((max(2, w), max(2, h)), Image.Resampling.LANCZOS)
                im.save(png_img, "PNG")
        png_slides.append(png_img)

    progress_cb(75, "Video birleştiriliyor...")
    m_id = re.search(r"/(?:photo|video)/(\d+)", photo_url)
    post_id = m_id.group(1) if m_id else "photo"
    out_mp4 = os.path.join(tmp_dir, f"tiktok_photo_{post_id}.mp4")

    if len(png_slides) == 1:
        cmd = [
            ffmpeg_exe, "-y",
            "-loop", "1", "-framerate", "1", "-i", png_slides[0],
            "-i", audio_path,
            "-c:v", "libx264", "-tune", "stillimage", "-pix_fmt", "yuv420p",
            "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
            "-c:a", "aac", "-b:a", "192k",
            "-shortest", "-movflags", "+faststart",
            out_mp4,
        ]
    else:
        concat_txt = os.path.join(tmp_dir, "slides.txt")
        with open(concat_txt, "w", encoding="utf-8") as cf:
            for _ in range(6):
                for s in png_slides:
                    safe_s = s.replace("\\", "/")
                    cf.write(f"file '{safe_s}'\nduration 3\n")
            safe_last = png_slides[-1].replace("\\", "/")
            cf.write(f"file '{safe_last}'\n")
        cmd = [
            ffmpeg_exe, "-y",
            "-f", "concat", "-safe", "0", "-i", concat_txt,
            "-i", audio_path,
            "-c:v", "libx264", "-pix_fmt", "yuv420p",
            "-vf", "scale=1080:-2:force_original_aspect_ratio=decrease,pad=1080:ceil(ih/2)*2:(ow-iw)/2:0:black",
            "-c:a", "aac", "-b:a", "192k",
            "-shortest", "-movflags", "+faststart",
            out_mp4,
        ]

    subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return out_mp4


VIDEO_QUALITY_MAP = {
    "best": "bv*+ba/b",
    "1080": "bv*[height<=1080]+ba/b[height<=1080]/bv*+ba/b",
    "720": "bv*[height<=720]+ba/b[height<=720]/bv*+ba/b",
    "480": "bv*[height<=480]+ba/b[height<=480]/bv*+ba/b",
}


def download_media(
    url: str,
    fmt: str,
    progress_cb: Callable[[int, str], None],
    quality: str = "best",
    allow_playlist: bool = False,
    cancel_event: Optional[threading.Event] = None,
) -> list[tuple[str, int, str]]:
    ffmpeg_exe = imageio_ffmpeg.get_ffmpeg_exe()
    out_dir = get_output_dir()

    def _check_cancel():
        if cancel_event and cancel_event.is_set():
            raise DownloadCancelled("İndirme iptal edildi.")

    with tempfile.TemporaryDirectory() as tmp_dir:
        progress_cb(5, "Bağlantı çözümleniyor...")
        _check_cancel()

        if fmt == "IMAGE":
            if re.search(r"\.(jpe?g|png|webp)(\?.*)?$", url, re.IGNORECASE):
                img_url = url
            else:
                progress_cb(20, "Yüksek çözünürlüklü görsel aranıyor...")
                html = _fetch_text(url)
                img_url = _resolve_high_res_image(url, html)
                if not img_url:
                    raise RuntimeError("Bu sayfadan yüksek çözünürlüklü görsel alınamadı.")
            _check_cancel()
            progress_cb(55, "Görsel indiriliyor...")
            tmp_raw = os.path.join(tmp_dir, "dl_img")
            ctype = _download_file(img_url, tmp_raw, referer=url)
            ext = "png" if ("png" in ctype.lower() or ".png" in img_url.lower()) else ("webp" if ("webp" in ctype.lower() or ".webp" in img_url.lower()) else "jpg")
            dest = _unique_dest_path(out_dir, f"mechi_img.{ext}")
            shutil.copy2(tmp_raw, dest)
            progress_cb(100, "İndirme tamamlandı")
            return [(dest, os.path.getsize(dest), "IMG")]

        want_mp3 = fmt == "MP3"
        src_files: list[str] = []

        def _hook(d):
            _check_cancel()
            if d.get("status") == "downloading":
                total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
                downloaded = d.get("downloaded_bytes") or 0
                if total > 0:
                    pct = int((downloaded / total) * 85) + 5
                    progress_cb(min(pct, 90), f"İndiriliyor... %{min(pct, 90)}")

        ydl_opts = {
            "quiet": True,
            "no_warnings": True,
            "noplaylist": not allow_playlist,
            "restrictfilenames": True,
            "ffmpeg_location": ffmpeg_exe,
            "outtmpl": os.path.join(tmp_dir, "%(autonumber)s_%(title).45s_%(id)s.%(ext)s"),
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
        except DownloadCancelled:
            raise
        except Exception as exc:
            _check_cancel()
            msg = str(exc)
            m_photo = re.search(r"https?://(?:www\.|m\.)?tiktok\.com/[^\s]+/photo/\d+[^\s]*", msg)
            photo_url = m_photo.group(0) if m_photo else (url if "/photo/" in url else None)
            if photo_url and ("Unsupported URL" in msg or "/photo/" in photo_url):
                src_files = [_download_tiktok_photo_mode(photo_url, tmp_dir, want_mp3, ffmpeg_exe, progress_cb, cancel_event)]
            elif _is_x_url(url):
                audio_br = f"{quality}k" if quality in ("320", "192", "128") else "320k"
                x_res = _download_x_syndication(url, tmp_dir, want_mp3, ffmpeg_exe, progress_cb, audio_br, cancel_event)
                saved_x: list[tuple[str, int, str]] = []
                for fpath, x_tag in x_res:
                    dest = _unique_dest_path(out_dir, os.path.basename(fpath))
                    shutil.copy2(fpath, dest)
                    saved_x.append((dest, os.path.getsize(dest), x_tag))
                progress_cb(100, "İndirme tamamlandı")
                return saved_x
            elif not want_mp3 and _is_instagram_url(url) and any(k in msg.lower() for k in ("no video", "there is no video", "unsupported url", "no media")):
                ig_res = _download_instagram_photo_post(url, tmp_dir, ffmpeg_exe, progress_cb, cancel_event)
                saved_ig: list[tuple[str, int, str]] = []
                for fpath, ig_tag in ig_res:
                    dest = _unique_dest_path(out_dir, os.path.basename(fpath))
                    shutil.copy2(fpath, dest)
                    saved_ig.append((dest, os.path.getsize(dest), ig_tag))
                progress_cb(100, "İndirme tamamlandı")
                return saved_ig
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
                return [(dest, os.path.getsize(dest), "IMG")]
            else:
                raise

        _check_cancel()
        if not src_files:
            candidates = sorted(
                os.path.join(tmp_dir, f)
                for f in os.listdir(tmp_dir)
                if os.path.isfile(os.path.join(tmp_dir, f)) and not f.endswith((".part", ".ytdl"))
            )
            if want_mp3:
                mp3s = [c for c in candidates if c.lower().endswith(".mp3")]
                candidates = mp3s or candidates
            if not candidates:
                raise RuntimeError("İndirilen dosya bulunamadı.")
            src_files = candidates

        progress_cb(95, "Klasöre kaydediliyor...")
        saved: list[tuple[str, int, str]] = []
        tag = "MP3" if want_mp3 else "MP4"
        for src_file in src_files:
            dest = _unique_dest_path(out_dir, os.path.basename(src_file))
            shutil.copy2(src_file, dest)
            saved.append((dest, os.path.getsize(dest), tag))
        progress_cb(100, "İndirme tamamlandı")
        return saved

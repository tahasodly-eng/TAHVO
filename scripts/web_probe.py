"""Probe which sites yt-dlp can download from a datacenter server (for a possible TAHVO web version).
For each site, tries the sample links from yt-dlp's own test list until one works, and actually downloads a small file."""
import json, os, sys, time, traceback
import yt_dlp
from yt_dlp.extractor import gen_extractor_classes

SITES = {
    'YouTube': ['YoutubeIE'], 'YouTube Shorts': ['YoutubeIE'],
    'TikTok': ['TikTokIE'], 'Facebook': ['FacebookIE'], 'Instagram': ['InstagramIE'],
    'X (Twitter)': ['TwitterIE'], 'Vimeo': ['VimeoIE'], 'Dailymotion': ['DailymotionIE'],
    'Reddit': ['RedditIE'], 'SoundCloud': ['SoundcloudIE'], 'Twitch clips': ['TwitchClipsIE'],
    'Pinterest': ['PinterestIE'], 'Snapchat Spotlight': ['SnapchatSpotlightIE'], 'Threads': ['ThreadsIE'],
}
EXTRA = {  # well-known public links, tried before the test list
    'YouTube': ['https://www.youtube.com/watch?v=jNQXAC9IVRw', 'https://www.youtube.com/watch?v=dQw4w9WgXcQ'],
    'YouTube Shorts': ['https://www.youtube.com/shorts/tPEE9ZwTmy0'],
}
classes = {c.__name__: c for c in gen_extractor_classes()}

def test_urls(names):
    out = []
    for n in names:
        c = classes.get(n)
        if not c: continue
        for t in list(getattr(c, '_TESTS', []) or [])[:12]:
            if isinstance(t, dict) and t.get('url') and not t.get('only_matching') and not t.get('skip'):
                out.append(t['url'])
    return out

os.makedirs('probe_out/files', exist_ok=True)
results = []
for site, names in SITES.items():
    urls = (EXTRA.get(site, []) + test_urls(names))[:6]
    attempts = []
    ok = None
    for u in urls:
        t0 = time.time()
        opts = {'quiet': True, 'no_warnings': True, 'noplaylist': True, 'socket_timeout': 20,
                'format': 'best[height<=480]/worst/best', 'max_filesize': 40_000_000,
                'outtmpl': f'probe_out/files/{site.split()[0]}_%(id)s.%(ext)s', 'retries': 1}
        try:
            with yt_dlp.YoutubeDL(opts) as y:
                info = y.extract_info(u, download=True)
                if info.get('_type') == 'playlist' and info.get('entries'):
                    info = next(iter(info['entries']))
                path = y.prepare_filename(info)
            size = os.path.getsize(path) if os.path.exists(path) else 0
            heights = sorted({f.get('height') for f in info.get('formats') or [] if f.get('height')})
            attempts.append({'url': u, 'ok': size > 0, 'sec': round(time.time() - t0, 1), 'size': size,
                             'title': (info.get('title') or '')[:60], 'best_height': heights[-1] if heights else None})
            if size > 0:
                ok = attempts[-1]; break
        except Exception as e:
            attempts.append({'url': u, 'ok': False, 'sec': round(time.time() - t0, 1), 'error': str(e).splitlines()[0][:220]})
    results.append({'site': site, 'ok': bool(ok), 'detail': ok, 'attempts': attempts})
    print(('OK   ' if ok else 'FAIL ') + site, flush=True)

json.dump(results, open('probe_out/results.json', 'w'), ensure_ascii=False, indent=1)
with open('probe_out/summary.txt', 'w') as f:
    f.write('yt-dlp ' + yt_dlp.version.__version__ + '\n')
    for r in results:
        if r['ok']:
            d = r['detail']; f.write(f"OK   {r['site']}: {d['sec']}s, {d['size']//1024} KB, up to {d['best_height']}p — {d['title']}\n")
        else:
            errs = '; '.join(a.get('error', '?')[:120] for a in r['attempts'][:3])
            f.write(f"FAIL {r['site']}: {errs}\n")
for d in os.listdir('probe_out/files'):
    os.remove(os.path.join('probe_out/files', d))  # don't publish the media itself

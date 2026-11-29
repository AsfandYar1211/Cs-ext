# Urdu Subs CloudStream repo

CloudStream extensions for Turkish series with Urdu subtitles:

| Extension  | Site                  |
|------------|-----------------------|
| MakkiTV    | https://makkitv.com   |
| GiveMe5    | https://giveme5.co    |
| QudratPlay | https://qudratplay.com|
| Telegram   | public t.me channels  |

Add this repo URL in CloudStream (Settings > Extensions > Add repository):

`https://raw.githubusercontent.com/YOUR_GITHUB_USER/YOUR_REPO_NAME/builds/repo.json`

## Telegram extension settings

Open CloudStream > Settings > Extensions > Telegram and tap the gear icon:

* **Channels** - public channel usernames (one row on the home page each).
* **Telegram endpoint (API)** - replace `https://t.me` with a mirror, your own gateway or a Cloudflare Worker.
  Optional **web proxy** template, e.g. `https://my-worker.workers.dev/?url={url}`.
  Mirror fallback tries `telegram.me` and `telegram.dog` automatically.
* **Proxy** - HTTP or SOCKS5 (host, port, optional login). Used for channel pages, posters and video playback.
* **Save & Test** checks that Telegram can be reached with the current settings.

## Disclaimer
These extensions work like a web browser: they fetch pages and video links from third-party websites.
No content is hosted by this repository or by the CloudStream app. Users are responsible for complying
with their local laws. For copyright concerns, contact the actual file hosts.

Licensed under GPLv3.

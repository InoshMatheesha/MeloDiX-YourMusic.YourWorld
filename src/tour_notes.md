## Fixed

- **Songs skipping by themselves after about 15 seconds.** YouTube has started handing out some song links that stop after the first few seconds of music. Melodix now notices this at once and gets a fresh link in the background, so the song keeps playing without a gap.
- **Songs that broke part way were skipped silently.** If a song's stream breaks, Melodix now starts it again from where it stopped, and shows a message if it still can't play.
- **Wrong song length on the seek bar** for some songs. Melodix no longer uses YouTube's low-quality video stream for music; songs cached from it are fetched again the first time you play them.

## Faster

- **Songs start about twice as fast.** Finding a song now takes about 2 seconds instead of 4 to 5. Melodix switches to a faster-starting version of its yt-dlp helper (about 24 MB, downloaded once in the background after you update; your first song still plays while it downloads).

Windows SmartScreen may warn because the installer is self-signed; choose **More info → Run anyway**.

**SHA-256** (Melodix_3.0.8_x64-setup.exe): `440518D61BEB96639951C99BFE088E2A070CFE3874CCA13C8C6CFCF36C951D67`
**Signed by** CN=MoOdY69, thumbprint `59476EE6B9DD8A52AE39E1075E912ABE2F3956F4`

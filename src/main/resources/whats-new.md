# What's new
<!--
  The new features and fixes of the NEXT release. Write it before pushing to master: the app shows it
  in "Update available" and once after updating, and the release workflow puts it on the GitHub release.
  Replace the list for every release (only what changed since the last release, not the whole history).
  Format: "## Heading", "- item", **bold**, `code`.
-->

## Livestream and recording work with the newest FFmpeg
- On a computer with **FFmpeg 9.1** (what a new install gets now), the livestream and recording stopped right away with "Option thread_queue_size … cannot be applied to input url". **Fixed**: LiveCat now works with FFmpeg 9.1 and with the earlier version.

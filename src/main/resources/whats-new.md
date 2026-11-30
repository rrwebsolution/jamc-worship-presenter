# What's new
<!--
  The new features and fixes of the NEXT release. Write it before pushing to master: the app shows it
  in "Update available" and once after updating, and the release workflow puts it on the GitHub release.
  Replace the list for every release (only what changed since the last release, not the whole history).
  Format: "## Heading", "- item", **bold**, `code`.
-->

## Iriun camera: no more freezing in recordings and the livestream
- An **Iriun phone camera** sends its pictures two at a time. LiveCat had room for only one, so about every other second picture was thrown away and the recording and livestream looked choppy or frozen while Iriun's own window stayed smooth. Now **every picture the phone sends is used** (measured: 11 to 15 new pictures a second in a recording).
- A camera set to **Auto** resolution now opens right away (before, it failed once on every start), and drops to 720p by itself when the phone is too slow at 1080p.

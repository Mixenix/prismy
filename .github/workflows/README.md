CI runs tests on Ubuntu, Windows and macOS, builds a distributable for each OS,
runs the packaged-runtime probe and uploads artifacts; tags `v*` attach them to a release.
Linux uses `packageLinuxTar`, Windows a ZIP of the app image, macOS a ZIP of the `.app`.

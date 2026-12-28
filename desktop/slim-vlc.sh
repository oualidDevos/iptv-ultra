#!/bin/sh
# Removes the parts of VLC that a player inside another app never uses: its own windows, streaming to others, discs and scripts.
# usage: slim-vlc.sh PLUGINS_FOLDER
set -e
cd "$1"
find . -type f \( \
  -name '*qt_plugin*' -o -name '*skins2*' -o -name '*macosx_plugin*' -o -name '*minimal_macosx*' -o -name '*lua_plugin*' -o \
  -name '*stream_out*' -o -name '*mux_*' -o -name '*access_output*' -o -name '*x264*' -o -name '*x265*' -o -name '*x26410b*' -o \
  -name '*libbluray*' -o -name '*dvdnav*' -o -name '*dvdread*' -o -name '*cdda*' -o -name '*vcd*' -o -name '*dshow*' -o -name '*screen_plugin*' -o \
  -name '*visual_plugin*' -o -name '*goom*' -o -name '*projectm*' -o -name '*glspectrum*' -o -name '*upnp*' -o -name '*sap_plugin*' -o -name '*podcast*' -o \
  -name '*bonjour*' -o -name '*mtp*' -o -name '*hotkeys*' -o -name '*gestures*' -o -name '*ntservice*' -o -name '*rc_plugin*' -o -name '*ncurses*' -o -name '*growl*' \
\) -exec rm -f {} +
rm -f plugins.dat

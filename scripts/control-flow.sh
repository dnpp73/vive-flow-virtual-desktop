#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
# shellcheck source=_env.sh
source "$ROOT_DIR/scripts/_env.sh"
ADB="$(resolve_adb)"
CMD="${1:-}"

case "$CMD" in
  recenter)
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_RECENTER
    ;;
  shape)
    MODE="${2:-toggle}"
    if [[ "$MODE" == "toggle" ]]; then
      "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_TOGGLE_SHAPE
    else
      "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_SHAPE --es mode "$MODE"
    fi
    ;;
  preset)
    NAME="${2:-next}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_PRESET --es name "$NAME"
    ;;
  next-display)
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_NEXT_DISPLAY
    ;;
  layout)
    DIST="${2:--1}"
    WIDTH="${3:--1}"
    RADIUS="${4:--1}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_LAYOUT \
      --ef dist "$DIST" --ef width "$WIDTH" --ef radius "$RADIUS"
    ;;
  scale)
    SCALE="${2:-2}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_SCALE --ei scale "$SCALE"
    ;;
  bitrate)
    MBPS="${2:-40}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_BITRATE --es mbps "$MBPS"
    ;;
  audio)
    MODE="${2:-toggle}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_AUDIO --es mode "$MODE"
    ;;
  res)
    W="${2:-0}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_RES --ei width "$W"
    ;;
  filter)
    MODE="${2:-next}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_FILTER --es mode "$MODE"
    ;;
  bg)
    PRESET="${2:-next}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_BG --es preset "$PRESET"
    ;;
  tracking)
    MODE="${2:-toggle}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_TRACKING --es mode "$MODE"
    ;;
  hud)
    MODE="${2:-toggle}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_HUD --es mode "$MODE"
    ;;
  direct-pad)
    MODE="${2:-toggle}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_DIRECT_PAD --es mode "$MODE"
    ;;
  lang)
    LANG_TAG="${2:-auto}"
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_SET_LANG --es lang "$LANG_TAG"
    ;;
  reset)
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_RESET
    ;;
  status)
    "$ADB" shell am broadcast -a org.dnpp.viveflowdesktop.ACTION_STATUS >/dev/null
    sleep 0.3
    "$ADB" logcat -d -s ViveFlowDesktop:I | grep -E "STATUS |HUD_STATUS |CTRL_PROBE |RENDER " | tail -n 10
    ;;
  *)
    cat >&2 <<EOF
Usage: $0 <command> [args]
  recenter                         Recenter screen in front of current view
  hud [open|close|toggle]          Toggle in-VR Quick Settings HUD
  direct-pad [on|off|toggle]       Toggle standalone touchpad resize (default: off / Trigger-guarded)
  lang [en|ja|auto]                Override VR HUD language (default: follow system locale)
  preset [reading|balanced|wide]   Apply spatial workspace preset
  shape [quad|cylinder|toggle]     Switch between flat (Quad) and curved (Cylinder)
  layout <dist> <width> [radius]   Set distance (m), width (m), cylinder radius (m) (-1 keeps current)
  filter [auto|2560|2048|1600]     Select text prefilter and layer width mode
  bg [dark|twilight|black|next]    Switch infinite horizon background theme
  tracking [6dof|3dof|toggle]      Switch tracking mode (6DoF / 3DoF seated)
  next-display                     Switch active Mac display
  scale [1|2]                      Set Mac capture scale (1=Standard, 2=Retina)
  bitrate [4|8|15|25|40|80|150]    Set HEVC target bitrate (Mbps)
  audio [on|off|mute|unmute|cycle] Control Mac audio stream / local mute (AAC-ELD)
  res [0|1600|2048|2560]           Set max desktop layer width in pixels (0=Auto)
  reset                            Reset all settings to defaults
  status                           Print current layout, VSync, and controller status
EOF
    exit 1
    ;;
esac

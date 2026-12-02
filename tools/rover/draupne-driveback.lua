-- DRAUPNE rover: the Pixhawk drives back by itself when the Pi is dead.
--
-- When the Pi (the only ground station, MAV_GCS_SYSID) stops, ArduRover's own RC failsafe stops the rover and puts it
-- in HOLD (RC_FS_TIMEOUT 0.5, FS_TIMEOUT 1.0, FS_ACTION 2: docs/rover/SITL-FINDINGS.md, c.). This script then waits
-- DRV_WAIT seconds and sends it home along its own track (SMART_RTL, else RTL) - only when:
--   * DRV_WAIT is above 0 (the Pi writes it: the pilot's link-loss wait; 0 = driving back is off, the default);
--   * the rover is armed and in HOLD, and the Pi is gone: no RC input (its overrides stopped) and no ground station
--     heard for DRV_GONE_MS;
--   * it has a 3D GPS fix and a position;
--   * every output in the DRV_OUTS bit mask (bit 0 = output 1; the two diffs) is at an end (within 25 us of
--     DRV_OUT_LO or DRV_OUT_HI).
-- Its speed is the Pixhawk's own WP_SPEED (RTL_SPEED 0), which the Pi keeps at the pilot's self-driving limit.
-- Once per stop: the Pi back (overrides again), a disarm or another mode ends it. It never arms, never changes a mode
-- other than HOLD, never moves an output.
--
-- Parameters (table key 72, prefix DRV_): DRV_WAIT (s, 0 off), DRV_OUTS (mask, default 12 = outputs 3, 4: the diffs;
-- no gear since round 4),
-- DRV_OUT_LO / DRV_OUT_HI (us, 1100 / 1900), DRV_GONE_MS (3000).

local KEY = 72
local MODE_HOLD, MODE_RTL, MODE_SMART_RTL = 4, 11, 12

assert(param:add_table(KEY, "DRV_", 6), "DRV_ table")
assert(param:add_param(KEY, 1, "WAIT", 0), "DRV_WAIT")
assert(param:add_param(KEY, 2, "OUTS", 12), "DRV_OUTS")
assert(param:add_param(KEY, 3, "OUT_LO", 1100), "DRV_OUT_LO")
assert(param:add_param(KEY, 4, "OUT_HI", 1900), "DRV_OUT_HI")
assert(param:add_param(KEY, 5, "GONE_MS", 3000), "DRV_GONE_MS")

local held_since = nil   -- when the Pi-gone HOLD began (ms)
local done = false       -- drove back (or decided not to) in this stop
local said = nil

local function say(text)
  if said ~= text then
    gcs:send_text(4, "DRAUPNE: " .. text)
    said = text
  end
end

local function now_ms()
  return millis():toint()
end

local function pi_gone()
  if rc:has_valid_input() then return false end
  local gone = param:get("DRV_GONE_MS") or 3000
  local ok, seen = pcall(function() return gcs:last_seen():toint() end)
  if ok and seen ~= nil and seen > 0 and now_ms() - seen < gone then return false end
  return true
end

local function outputs_at_ends()
  local mask = math.floor(param:get("DRV_OUTS") or 0)
  local lo = param:get("DRV_OUT_LO") or 1100
  local hi = param:get("DRV_OUT_HI") or 1900
  for chan = 0, 15 do
    if (mask >> chan) & 1 == 1 then
      local pwm = SRV_Channels:get_output_pwm_chan(chan)
      if pwm == nil or (math.abs(pwm - lo) > 25 and math.abs(pwm - hi) > 25) then return false, chan + 1 end
    end
  end
  return true, 0
end

local function position_ok()
  return gps:status(0) >= 3 and ahrs:get_position() ~= nil
end

function update()
  local wait = param:get("DRV_WAIT") or 0
  if wait <= 0 or not arming:is_armed() or not pi_gone() then
    held_since = nil
    done = false
    said = nil
    return
  end
  if done then return end
  if vehicle:get_mode() ~= MODE_HOLD then
    held_since = nil -- not stopped by the failsafe (yet), or another mode: nothing to do
    return
  end
  local t = now_ms()
  if held_since == nil then
    held_since = t
    say(string.format("Pi gone: holding, driving back in %d s", math.floor(wait)))
  end
  if t - held_since < wait * 1000 then return end
  done = true
  if not position_ok() then
    say("Pi gone: no GPS position, staying in HOLD")
    return
  end
  local ends, out = outputs_at_ends()
  if not ends then
    say(string.format("Pi gone: output %d not at an end, staying in HOLD", out))
    return
  end
  if vehicle:set_mode(MODE_SMART_RTL) then
    say("Pi gone: driving back along the track (SMART_RTL)")
  elseif vehicle:set_mode(MODE_RTL) then
    say("Pi gone: driving back straight home (RTL)")
  else
    say("Pi gone: SMART_RTL and RTL refused, staying in HOLD")
  end
  return
end

-- keep running if something throws: say it, try again in a second (the rover stays in HOLD meanwhile)
local function protected()
  local ok, err = pcall(update)
  if not ok then
    gcs:send_text(3, "draupne-driveback: " .. tostring(err))
    return protected, 1000
  end
  return protected, 200
end

gcs:send_text(6, "draupne-driveback.lua loaded")
return protected, 1000

-- draupne_switches.lua - DRAUPNE rover: the switched outputs (front diff, rear diff, gear) on ArduRover 4.7.
--
-- The Pi presses a switch by holding its RC channel above 1800 us (it sends 1900 for about 200 ms, then rests at
-- 1000). A press counts once the channel has stayed above 1800 for 60 ms; it flips the matching output once between
-- its SERVOn_MIN ("off": diff open, low gear) and SERVOn_MAX ("on"). The channel must drop below 1600 before the next
-- press counts. After a restart of the Pixhawk every switch is "off".
--
--   RC3 -> Script Out 1 (SERVOn_FUNCTION 94): front diff lock
--   RC4 -> Script Out 2 (SERVOn_FUNCTION 95): rear diff lock
--   RC6 -> Script Out 3 (SERVOn_FUNCTION 96): low/high gear
--
-- The outputs are found by their function, so any output may carry them. SERVOn_REVERSED 1 swaps the ends.
-- The lights are not here: their output passes RC5 through (SERVOn_FUNCTION 55).
--
-- Needs SCR_ENABLE 1 (a restart after it). DRAUPNE Link's "Set up a new rover" writes this file to APM/scripts/ on the
-- SD card by MAVLink FTP, sets the parameters and restarts the scripts. By hand: Mission Planner > Config > MAVFtp.
-- Only one script may drive outputs 94 - 96: the setup sets any other such script aside (saved on the PC first).

local SWITCHES = {
  { name = "Front diff", rc = 3, func = 94 },
  { name = "Rear diff",  rc = 4, func = 95 },
  { name = "Gear",       rc = 6, func = 96 },
}

local PRESS_US   = 1800 -- above this = pressed
local RELEASE_US = 1600 -- below this = released (0, no value, counts as released)
local HOLD_MS    = 60   -- pressed this long before it counts
local LOOP_MS    = 20   -- 50 times a second
local INFO, ERR  = 6, 3

local state = {}
for i = 1, #SWITCHES do
  state[i] = { on = false, latched = false, since = nil }
end

-- the output's "off" and "on" pulse, or nil when no output has this function
local function ends(func)
  local ch = SRV_Channels:find_channel(func) -- zero-based
  if ch == nil then
    return nil
  end
  local n = ch + 1
  local off = param:get(string.format("SERVO%d_MIN", n)) or 1100
  local on = param:get(string.format("SERVO%d_MAX", n)) or 1900
  if (param:get(string.format("SERVO%d_REVERSED", n)) or 0) == 1 then
    off, on = on, off
  end
  return math.floor(off), math.floor(on)
end

local function step(now, s, sw)
  local pwm = rc:get_pwm(sw.rc)
  if pwm ~= nil then
    if s.latched then
      if pwm < RELEASE_US then
        s.latched = false
        s.since = nil
      end
    elseif pwm > PRESS_US then
      if s.since == nil then
        s.since = now
      elseif now - s.since >= HOLD_MS then
        s.latched = true
        s.on = not s.on
        gcs:send_text(INFO, string.format("%s %s", sw.name, s.on and "ON" or "OFF"))
      end
    else
      s.since = nil
    end
  end
  local off, on = ends(sw.func)
  if off ~= nil then
    SRV_Channels:set_output_pwm(sw.func, s.on and on or off)
  end
end

local function update()
  local now = millis():toint()
  for i, sw in ipairs(SWITCHES) do
    step(now, state[i], sw)
  end
end

-- an error is reported and the loop goes on a second later; the outputs keep their last pulse meanwhile
local function loop()
  local ok, err = pcall(update)
  if not ok then
    gcs:send_text(ERR, "draupne_switches: " .. tostring(err))
    return loop, 1000
  end
  return loop, LOOP_MS
end

gcs:send_text(INFO, "draupne_switches ready")
return loop, 1000

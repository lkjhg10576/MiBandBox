// 传感器坐标同水平仪：表盘 +x 向右、+y 向上，z 垂直表面。
const START = 5           // 起挥阈值（m/s²）
const REST = 2            // 低于此值持续一段时间才接受下一次挥手
const REST_MS = 120
const COOLDOWN_MS = 600   // 屏蔽刹停、回摆与振动反馈
const SIDE_G = 4          // 侧立时 x 轴至少承受约 0.4g，排除看表时的小幅倾斜
const G = 9.8

// 静止时加速度计指向上方。左长边朝下时 +x 向上（+1），右长边朝下时 -x 向上（-1）。
function sideOf(x, y) {
  if (Math.abs(x) < SIDE_G || Math.abs(x) <= Math.abs(y)) return 0
  return x > 0 ? 1 : -1
}

export function createRemoteMotion() {
  let gx, gy, gz
  let last = null
  let quietSince = null
  let blockedUntil = 0
  let ready = false
  let candidate = ''
  let side = 0

  function mute(now, ms) {
    blockedUntil = Math.max(blockedUntil, now + ms)
    ready = false
    quietSince = null
    candidate = ''
  }

  // 逐帧更新重力基线，冷却期间也跟随手腕姿态。仅在确认方向时返回按键名。
  function feed(sample, now) {
    const { x, y, z } = sample
    const dt = now - last
    if (last === null || dt < 0 || dt > 250) {
      gx = x
      gy = y
      gz = z
      last = now
      blockedUntil = 0
      mute(now, 350)
      return ''
    }
    last = now
    const dx = x - gx, dy = y - gy, dz = z - gz
    const a = dt / (160 + dt)
    gx += dx * a
    gy += dy * a
    gz += dz * a

    const az = Math.abs(dz)
    const peak = Math.max(Math.abs(dx), Math.abs(dy), az)
    if (!candidate && peak <= REST) {
      if (quietSince === null) quietSince = now
      else if (now >= blockedUntil && now - quietSince >= REST_MS) {
        ready = true
        // 仅在回稳后采信重力。未侧立过时兼容竖持，短暂放平则沿用上一次朝向。
        side = sideOf(gx, gy) || side
      }
      return ''
    }
    quietSince = null
    if (!ready || (!candidate && peak < START)) return ''

    // 快速翻腕时法向突变，或从一边翻到另一边（x 差值接近 2g），总量仍接近 1g。
    // 斜戴下挥也会使 x 短暂变号，不能仅凭符号变化判为翻腕。
    if ((az > REST || Math.abs(dx) > 1.5 * G) && Math.abs(Math.sqrt(x * x + y * y + z * z) - G) < 0.6) {
      mute(now, 250)
      return ''
    }

    // 左长边朝下：(右, 上) = (-dy, dx)；右长边朝下：(右, 上) = (dy, -dx)。
    const right = side ? -side * dy : dx
    const up = side ? side * dx : dy
    const ax = Math.abs(right), ay = Math.abs(up)
    // 连续两帧主轴、符号一致。斜挥、敲击表面或单帧尖峰也要等回稳，
    // 否则减速的反向峰可能被当作另一次起挥。
    let dir = ''
    if (ax > 1.35 * Math.max(ay, az)) dir = right > 0 ? 'right' : 'left'
    if (ay > 1.35 * Math.max(ax, az)) dir = up > 0 ? 'up' : 'down'
    if (!candidate && dir) {
      candidate = dir
      return ''
    }
    const action = peak >= START * 0.6 && dir === candidate ? dir : ''
    mute(now, action ? COOLDOWN_MS : 250)
    return action
  }

  return { feed, mute }
}

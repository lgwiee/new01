import { ref, onMounted, onUnmounted } from 'vue'
import gsap from 'gsap'

/**
 * Scroll Reveal - 入场动画
 * @param {Object} options
 * @param {string} options.from - 起始样式, e.g. '{ opacity: 0, y: 24 }'
 * @param {string} options.to - 结束样式, e.g. '{ opacity: 1, y: 0 }'
 * @param {number} options.duration - 动画时长 (秒)
 * @param {number} options.delay - 延迟 (秒)
 * @param {string} options.ease - GSAP ease string
 * @param {number} options.stagger - 兄弟元素错开时长 (秒)
 * @param {string} options.selector - 子元素选择器, 留空则动画自身
 */
export function useScrollReveal(options = {}) {
  const el = ref(null)
  let ctx = null

  const defaults = {
    from: { opacity: 0, y: 24 },
    to: { opacity: 1, y: 0 },
    duration: 0.6,
    delay: 0,
    ease: 'power3.out',
    stagger: 0.06,
    selector: null
  }
  const cfg = { ...defaults, ...options }

  onMounted(() => {
    if (!el.value) return

    const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    if (prefersReduced) return

    const targets = cfg.selector ? el.value.querySelectorAll(cfg.selector) : [el.value]
    if (!targets.length) return

    ctx = gsap.context(() => {
      gsap.fromTo(
        targets,
        cfg.from,
        {
          ...cfg.to,
          duration: cfg.duration,
          delay: cfg.delay,
          ease: cfg.ease,
          stagger: cfg.stagger,
          scrollTrigger: {
            trigger: cfg.selector ? el.value : el.value,
            start: 'top 88%',
            once: true
          }
        }
      )
    }, el.value)
  })

  onUnmounted(() => {
    ctx?.revert()
  })

  return { el }
}

/**
 * CountUp - 数字滚动动画
 * @param {Object} options
 * @param {number} options.from - 起始数字
 * @param {number} options.to - 目标数字
 * @param {number} options.duration - 动画时长 (秒)
 * @param {Function} options.formatter - 格式化函数
 * @param {Function} options.onUpdate - 每次更新回调
 * @param {Function} options.onComplete - 完成回调
 */
export function useCountUp(options = {}) {
  const displayed = ref(options.from ?? 0)
  let ctx = null

  function animate(targetEl) {
    if (!targetEl) return

    const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    if (prefersReduced) {
      displayed.value = options.to
      options.onUpdate?.(options.to)
      options.onComplete?.()
      return
    }

    const obj = { val: options.from ?? 0 }
    ctx = gsap.to(obj, {
      val: options.to,
      duration: options.duration ?? 1.5,
      ease: 'power2.out',
      onUpdate() {
        const v = options.formatter ? options.formatter(obj.val) : Math.round(obj.val)
        displayed.value = v
        options.onUpdate?.(v)
      },
      onComplete: options.onComplete
    })
  }

  onUnmounted(() => {
    ctx?.kill()
  })

  return { displayed, animate }
}

/**
 * 3D Tilt Card Effect - 鼠标跟随倾斜效果
 */
export function useTilt(el, options = {}) {
  const intensity = options.intensity ?? 12

  function onMouseMove(e) {
    if (!el.value) return
    const rect = el.value.getBoundingClientRect()
    const x = (e.clientX - rect.left) / rect.width - 0.5
    const y = (e.clientY - rect.top) / rect.height - 0.5

    gsap.to(el.value, {
      rotateY: x * intensity,
      rotateX: -y * intensity,
      transformPerspective: 800,
      duration: 0.4,
      ease: 'power2.out'
    })
  }

  function onMouseLeave() {
    gsap.to(el.value, {
      rotateY: 0,
      rotateX: 0,
      duration: 0.6,
      ease: 'elastic.out(1, 0.5)'
    })
  }

  function mount() {
    const dom = el.value
    if (!dom) return
    dom.addEventListener('mousemove', onMouseMove)
    dom.addEventListener('mouseleave', onMouseLeave)
  }

  function unmount() {
    const dom = el.value
    if (!dom) return
    dom.removeEventListener('mousemove', onMouseMove)
    dom.removeEventListener('mouseleave', onMouseLeave)
  }

  return { mount, unmount }
}

/**
 * Match Ring - SVG 圆环进度动画
 */
export function useMatchRing(options = {}) {
  const progress = ref(0)
  let ctx = null

  function animate(targetProgress, duration = 1.5) {
    const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    const start = { val: 0 }

    if (prefersReduced) {
      progress.value = targetProgress
      return
    }

    ctx?.kill()
    ctx = gsap.to(start, {
      val: targetProgress,
      duration,
      ease: 'power2.out',
      onUpdate() {
        progress.value = Math.round(start.val)
      }
    })
  }

  function getDashOffset(radius, percent) {
    const circumference = 2 * Math.PI * radius
    return circumference - (percent / 100) * circumference
  }

  onUnmounted(() => {
    ctx?.kill()
  })

  return { progress, animate, getDashOffset }
}

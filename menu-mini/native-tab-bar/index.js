Component({
  data: { items: [], selected: '' },
  lifetimes: { attached() { this.refresh() } },
  pageLifetimes: { show() { this.refresh() } },
  methods: {
    refresh() {
      const state = getApp().globalData?.gdTabState || {}
      const skin = state.skin === 'matcha' ? 'matcha' : 'cream'
      const tabs = [
        ['dish', '菜谱', '/pages/dish/List'],
        ['menu', '食集', '/pages/menu/List'],
        ...(state.agent ? [['agent', '咕嘟', '/pages/agent/Index']] : []),
        ['pantry', '我家余量', '/pages/pantry/List'],
      ]
      const pages = getCurrentPages()
      const selected = '/' + (pages[pages.length - 1]?.route || '')
      this.setData({
        selected, items: tabs.map(([key, text, path]) => ({
          text, path, icon: '/static/tabbar/' + key + '-' + skin + (path === selected ? '-on' : '') + '.png'
        })),
        color: state.color || '#D17A3C', caption: state.caption || '#9C8C7A', background: state.background || '#fff'
      })
    },
    select(e) {
      const path = e.currentTarget.dataset.path
      if (path && path !== this.data.selected) wx.switchTab({ url: path })
    }
  }
})

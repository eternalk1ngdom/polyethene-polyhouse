<script setup lang="ts">
import { computed, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { ElButton, ElIcon, ElInput } from 'element-plus'
import { ArrowDown, ArrowRight, Crop, Search, Switch, TrendCharts } from '@element-plus/icons-vue'
import { toolRegistry } from '../config/toolRegistry'
import ToolArtwork from '../components/ToolArtwork.vue'
import { starTide } from '../config/starTide'

/** 分类只筛选真实注册工具，不生成尚未交付的入口。 */
interface Category {
  /** 独立日报可单独筛选，工具分类继续沿用原注册表。 */
  value: 'all' | 'trend' | 'text' | 'image'
  /** 可见名称同时用于辅助阅读。 */
  label: string
}
const categories: readonly Category[] = [
  { value: 'all', label: '全部工具' },
  { value: 'trend', label: '开源资讯' },
  { value: 'text', label: '文本处理' },
  { value: 'image', label: '图片处理' },
]
const query = ref('')
const category = ref<Category['value']>('all')
const router = useRouter()
const toolIcons = { Switch, Crop, TrendCharts }
// 星潮沿用独立路由，在首页作为顶部宽幅精选卡，与下方两个本地工具共用筛选。
const galleryTools = [
  {
    ...starTide,
    actionLabel: '阅读星潮',
    code: starTide.name,
    category: 'trend',
    icon: 'TrendCharts',
    accent: 'mist',
    status: 'available',
    plannedFeatures: ['GitHub 每日精选', 'AI 中文深度解读', '近 7 日风向观察'],
  } as const,
  ...toolRegistry.map((tool) => ({
    ...tool,
    actionLabel: tool.status === 'available' ? tool.actionLabel : '查看计划',
  })),
]
// 首页只筛选本地入口，不上传关键词或请求日报。
const needle = computed(() => query.value.trim().toLocaleLowerCase())
function matchesSearch(fields: readonly string[]): boolean {
  return fields.join(' ').toLocaleLowerCase().includes(needle.value)
}
const visibleTools = computed(() =>
  galleryTools.filter(
    (tool) =>
      (category.value === 'all' || tool.category === category.value) &&
      matchesSearch([
        tool.title,
        tool.subtitle,
        tool.tag,
        tool.description,
        ...tool.plannedFeatures,
      ]),
  ),
)
function resetFilters(): void {
  query.value = ''
  category.value = 'all'
}
/** 建议词跨分类可用；同时回到全部分类，避免先选分类再点建议词时出现空结果。 */
function suggest(keyword: string): void {
  query.value = keyword
  category.value = 'all'
}
/** 搜索即时筛选；按 Enter 也把键盘用户带到结果区。 */
async function showResults(): Promise<void> {
  await router.push({ path: '/', hash: '#tools' })
}
</script>

<template>
  <div class="home-page">
    <section class="hero" aria-labelledby="hero-title">
      <p class="hero-label">给日常一点灵感，给繁琐一个解法。</p>
      <h1 id="hero-title">好用的小工具，<br />让生活轻一点。</h1>
      <p class="hero-description">
        文字、图片，还有更多小小的可能。<br class="mobile-break" />在聚妙屋，找到你的顺手工具。
      </p>
      <form class="tool-search" role="search" @submit.prevent="showResults">
        <ElInput v-model="query" aria-label="搜索工具" placeholder="你想解决什么小麻烦？" clearable
          ><template #prefix
            ><ElIcon><Search /></ElIcon></template
        ></ElInput>
        <RouterLink
          :to="{ path: '/', hash: '#tools' }"
          class="search-action"
          aria-label="查看工具搜索结果"
          ><ElIcon><ArrowRight /></ElIcon
        ></RouterLink>
      </form>
      <div class="popular-searches">
        <span>试试搜索</span><button type="button" @click="suggest('日报')">开源日报</button
        ><button type="button" @click="suggest('文本')">文本替换</button
        ><button type="button" @click="suggest('文件夹')">文件夹处理</button
        ><button type="button" @click="suggest('图片')">图片处理</button>
      </div>
      <RouterLink class="discover-link" :to="{ path: '/', hash: '#tools' }"
        >发现小工具<ElIcon><ArrowDown /></ElIcon
      ></RouterLink>
    </section>
    <section id="tools" class="tools-section" aria-labelledby="tools-title">
      <div class="gallery-toolbar">
        <h2 id="tools-title">发现顺手的可能<span>THE TOOL COLLECTION</span></h2>
        <div class="categories" role="group" aria-label="工具分类">
          <button
            v-for="item in categories"
            :key="item.value"
            type="button"
            :class="{ selected: category === item.value }"
            :aria-pressed="category === item.value"
            @click="category = item.value"
          >
            {{ item.label }}
          </button>
        </div>
      </div>
      <p class="results-count" role="status">
        {{ query.trim() ? `“${query.trim()}” · ` : '' }}{{ visibleTools.length }} 个结果
      </p>
      <div v-if="visibleTools.length" class="tool-grid">
        <article
          v-for="tool in visibleTools"
          :key="tool.code"
          class="tool-card"
          :class="{ 'is-featured': tool.category === 'trend' }"
        >
          <RouterLink
            :to="tool.route"
            class="artwork-link"
            :aria-label="
              tool.category === 'trend' ? tool.actionLabel : `${tool.actionLabel}（${tool.title}）`
            "
            ><ToolArtwork :kind="tool.category" :featured="tool.category === 'trend'" /><span
              v-if="tool.category !== 'trend'"
              class="artwork-cta"
              >{{ tool.actionLabel }}<ElIcon><ArrowRight /></ElIcon></span
          ></RouterLink>
          <div class="card-body">
            <div class="card-meta">
              <span class="tool-icon" :class="tool.accent"
                ><ElIcon><component :is="toolIcons[tool.icon]" /></ElIcon></span
              ><RouterLink :to="tool.route" class="tool-title"
                ><h3>{{ tool.title }}</h3>
                <span>{{ tool.subtitle }}</span></RouterLink
              ><span class="tool-status" :class="{ available: tool.status === 'available' }">{{
                tool.category === 'trend'
                  ? '每日更新'
                  : tool.status === 'available'
                    ? '已开放'
                    : '筹备中'
              }}</span>
            </div>
            <p class="tool-description">{{ tool.description }}</p>
            <ul
              v-if="tool.category === 'trend' && tool.plannedFeatures.length"
              class="featured-highlights"
              aria-label="栏目看点"
            >
              <li v-for="item in tool.plannedFeatures" :key="item">{{ item }}</li>
            </ul>
            <div class="card-footer">
              <div class="tool-tags">
                <span>{{ tool.tag }}</span
                ><span>{{
                  tool.category === 'trend'
                    ? '在线阅读 · 无需登录'
                    : tool.status === 'available'
                      ? '本地运行 · 无需登录'
                      : '尚未开放处理'
                }}</span>
              </div>
              <RouterLink
                v-if="tool.category === 'trend'"
                :to="tool.route"
                class="featured-cta"
                >{{ tool.actionLabel }}<ElIcon><ArrowRight /></ElIcon
              ></RouterLink>
            </div>
          </div>
        </article>
      </div>
      <div v-else class="empty-search">
        <ElIcon><Search /></ElIcon>
        <h3>还没有找到这个工具</h3>
        <p>换个关键词，或看看全部工具。</p>
        <ElButton @click="resetFilters">查看全部工具</ElButton>
      </div>
    </section>
  </div>
</template>

<style scoped>
.home-page {
  width: min(1320px, calc(100% - 96px));
  margin: auto;
}
.hero {
  text-align: center;
  padding: 52px 16px 38px;
}
.hero-label {
  display: inline-block;
  background: var(--ph-cream);
  border-radius: 99px;
  padding: 10px 18px;
  font-size: 13px;
  margin: 0 0 22px;
}
h1 {
  font-size: clamp(40px, 4.8vw, 68px);
  font-weight: 650;
  line-height: 1.3;
  letter-spacing: -2px;
  margin: 0;
}
.hero-description {
  color: var(--ph-muted);
  font-size: 16px;
  line-height: 1.9;
  margin: 20px 0 24px;
}
.mobile-break {
  display: none;
}
.tool-search {
  display: flex;
  align-items: center;
  width: min(620px, 100%);
  margin: auto;
  padding: 7px 8px 7px 18px;
  background: var(--ph-soft);
  border: 1px solid var(--ph-line);
  border-radius: 99px;
  transition:
    border-color 0.2s,
    box-shadow 0.2s;
}
.tool-search:hover,
.tool-search:focus-within {
  border-color: var(--ph-accent);
  box-shadow: 0 0 0 4px var(--ph-pink-soft);
}
.tool-search :deep(.el-input__wrapper) {
  background: transparent;
  box-shadow: none;
  padding-left: 0;
}
.tool-search :deep(.el-input__inner) {
  height: 40px;
  font-size: 15px;
  outline: none;
}
.tool-search :deep(.el-input__prefix) {
  margin-right: 10px;
  font-size: 20px;
  color: var(--ph-muted);
}
.search-action {
  flex-shrink: 0;
  display: grid;
  place-items: center;
  width: 46px;
  height: 46px;
  background: var(--ph-brand);
  color: var(--ph-on-brand);
  border-radius: 50%;
  font-size: 22px;
  transition:
    background 0.2s,
    color 0.2s;
}
.search-action:hover,
.search-action:focus-visible {
  background: var(--ph-accent-strong);
  color: #ffffff;
}
.popular-searches {
  display: flex;
  justify-content: center;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
  font-size: 12px;
  color: var(--ph-muted);
}
.popular-searches button {
  background: var(--ph-elevated);
  border: 1px solid var(--ph-line);
  border-radius: 99px;
  padding: 8px 14px;
  min-height: 44px;
  color: var(--ph-ink);
  cursor: pointer;
}
.popular-searches button:hover {
  background: var(--ph-soft);
}
.discover-link {
  display: inline-flex;
  gap: 10px;
  align-items: center;
  margin-top: 20px;
  padding: 8px;
  font-size: 13px;
  color: var(--ph-muted);
}
.discover-link:hover,
.discover-link:focus-visible {
  color: var(--ph-accent-strong);
}
.gallery-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 24px;
  padding-top: 12px;
}
h2 {
  margin: 0;
  font-size: 24px;
  font-weight: 650;
}
.gallery-toolbar h2 span {
  display: block;
  margin-top: 9px;
  color: var(--ph-muted);
  font-size: 10px;
  font-weight: 500;
  letter-spacing: 1.5px;
}
.categories {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}
.categories button {
  min-height: 44px;
  padding: 10px 19px;
  background: var(--ph-surface);
  border: 1px solid transparent;
  border-radius: 99px;
  cursor: pointer;
  font-size: 14px;
  color: var(--ph-muted);
}
.categories button.selected {
  background: var(--ph-soft);
  color: var(--ph-ink);
  border-color: var(--ph-line);
  font-weight: 600;
}
.categories button:hover {
  color: var(--ph-ink);
}
.results-count {
  font-size: 12px;
  color: var(--ph-muted);
  margin: 20px 0 16px;
  overflow-wrap: anywhere;
}
.tool-grid {
  --star-tide-cover: var(--st-sky);
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 32px;
}
.tool-card {
  min-width: 0;
}
.tool-card.is-featured {
  grid-column: 1 / -1;
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(0, 1fr);
  align-items: stretch;
  border: 1px solid var(--ph-line);
  border-radius: 22px;
  background: var(--ph-elevated);
  overflow: hidden;
}
.tool-card.is-featured .artwork-link {
  border-radius: 0;
  height: 100%;
}
.tool-card.is-featured .card-body {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: clamp(22px, 3vw, 34px);
}
.tool-card.is-featured .card-meta {
  padding-top: 0;
}
.tool-card.is-featured h3 {
  font-size: clamp(22px, 2.2vw, 26px);
}
.tool-card.is-featured .tool-description {
  font-size: 15px;
  margin: 14px 0 0;
}
.featured-highlights {
  list-style: none;
  margin: 16px 0 0;
  padding: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.featured-highlights li {
  padding: 5px 11px;
  border-radius: 99px;
  border: 1px solid var(--st-line);
  background: var(--st-card-soft);
  color: var(--st-ink);
  font-size: 12px;
  font-weight: 500;
}
.card-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px 16px;
  margin-top: 14px;
}
.tool-card.is-featured .card-footer {
  margin-top: 22px;
  padding-top: 18px;
  border-top: 1px solid var(--ph-line);
}
.featured-cta {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  min-height: 44px;
  padding: 10px 20px;
  border-radius: 99px;
  background: var(--ph-brand);
  color: var(--ph-on-brand);
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  transition:
    background 0.2s,
    color 0.2s;
}
.featured-cta:hover,
.featured-cta:focus-visible {
  background: var(--ph-accent-strong);
  color: #ffffff;
}
.artwork-link {
  position: relative;
  display: block;
  overflow: hidden;
  border-radius: 18px;
}
.artwork-cta {
  display: flex;
  align-items: center;
  gap: 10px;
  position: absolute;
  right: 20px;
  bottom: 20px;
  padding: 11px 17px;
  border-radius: 99px;
  background: var(--ph-brand);
  color: var(--ph-on-brand);
  font-size: 12px;
  font-weight: 550;
  transition:
    background 0.2s,
    color 0.2s;
}
.artwork-link:hover .artwork-cta,
.artwork-link:focus-visible .artwork-cta {
  background: var(--ph-accent-strong);
  color: #ffffff;
}
.card-meta {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 18px 0 0;
}
.tool-icon {
  width: 36px;
  height: 36px;
  display: grid;
  place-items: center;
  border-radius: 10px;
  font-size: 18px;
  color: var(--ph-ink);
  flex-shrink: 0;
}
.lilac {
  background: var(--ph-lilac);
}
.peach {
  background: var(--ph-peach);
}
.mist {
  background: var(--star-tide-cover);
}
.tool-title {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
}
h3 {
  margin: 0;
  font-size: 18px;
  font-weight: 650;
}
.tool-title > span {
  font-size: 12px;
  color: var(--ph-muted);
}
.tool-status {
  margin-left: auto;
  font-size: 11px;
  border: 1px solid var(--ph-line);
  border-radius: 6px;
  padding: 4px 8px;
  white-space: nowrap;
  color: var(--ph-muted);
}
.tool-status.available {
  background: var(--ph-cream);
  border-color: var(--ph-line);
  color: var(--ph-ink);
}
.tool-description {
  font-size: 14px;
  color: var(--ph-muted);
  line-height: 1.8;
  margin: 12px 0 0;
}
.tool-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  color: var(--ph-muted);
  font-size: 11px;
}
.tool-tags span {
  padding: 5px 9px;
  background: var(--ph-soft);
  border-radius: 5px;
}
.empty-search {
  text-align: center;
  padding: 64px 20px;
  background: var(--ph-soft);
  border-radius: 18px;
}
.empty-search > .el-icon {
  font-size: 32px;
  color: var(--ph-muted);
}
.empty-search h3 {
  margin-top: 16px;
}
.empty-search p {
  color: var(--ph-muted);
  font-size: 14px;
}
@media (max-width: 860px) {
  .tool-card.is-featured {
    grid-template-columns: 1fr;
    border-radius: 18px;
  }
  .tool-card.is-featured .card-body {
    padding: 20px;
  }
}
@media (max-width: 760px) {
  .home-page {
    width: calc(100% - 40px);
  }
  .hero {
    padding: 40px 0 30px;
  }
  .hero-description {
    font-size: 14px;
  }
  .mobile-break {
    display: initial;
  }
  .gallery-toolbar {
    align-items: flex-start;
    flex-direction: column;
    gap: 18px;
  }
  .tool-grid {
    gap: 28px;
    grid-template-columns: 1fr;
  }
  .categories {
    width: 100%;
    gap: 4px;
  }
  .categories button {
    flex: 1 1 auto;
    padding: 10px 6px;
    font-size: 13px;
    white-space: nowrap;
  }
  .tool-search {
    padding-left: 14px;
  }
  .popular-searches {
    gap: 6px;
  }
  .popular-searches button {
    padding: 8px 10px;
  }
  .tool-title {
    flex-wrap: wrap;
    gap: 4px 8px;
  }
  .artwork-cta {
    right: 14px;
    bottom: 14px;
  }
  .featured-cta {
    width: 100%;
    justify-content: center;
  }
}
</style>

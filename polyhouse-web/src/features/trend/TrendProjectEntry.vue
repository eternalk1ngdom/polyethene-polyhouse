<script setup lang="ts">
import { computed } from 'vue'
import { ElIcon } from 'element-plus'
import { StarFilled } from '@element-plus/icons-vue'
import type { TrendProject } from '../../api/trend'
import { prefetchRoute } from '../../utils/routePrefetch'
import { languageColor } from './languageColors'
import {
  categoryLabel,
  categoryPillStyle,
  presenceBadge,
  risingStarDetail,
  trendNumber,
} from './presentation'

interface Props {
  /** 排名和星标取自同一期，筛选后仍可与来源逐项核对。 */
  project: TrendProject
  /** 保留真实地址，让新标签页、复制链接与键盘访问自然工作。 */
  href: string
}
interface Emits {
  open: [event: MouseEvent, fullName: string]
}
const props = defineProps<Props>()
const emit = defineEmits<Emits>()
const badge = computed(() => presenceBadge(props.project.presence))
/** 强异动（空降前 5 / 新上榜 / 重回榜单）跟在标题末尾凸显黑马；连榜则降噪放右侧热度列。 */
const highlightBadge = computed(() =>
  badge.value && badge.value.tone !== 'streak' ? badge.value : null,
)
const streakBadge = computed(() =>
  badge.value && badge.value.tone === 'streak' ? badge.value : null,
)
const risingStarTitle = computed(() =>
  props.project.risingStar
    ? risingStarDetail(props.project.totalStars, props.project.starsAdded)
    : '',
)
</script>
<template>
  <article class="entry">
    <span class="rank" :aria-label="`来源排名 ${project.rankNum}`">{{
      String(project.rankNum).padStart(2, '0')
    }}</span>
    <div class="summary">
      <div class="title-line">
        <h2>
          <a
            :id="'repo-' + project.fullName"
            :href="href"
            @pointerenter="prefetchRoute('/trend-detail')"
            @focus="prefetchRoute('/trend-detail')"
            @click="emit('open', $event, project.fullName)"
            ><span class="org">{{ project.fullName.split('/')[0] }}/</span><wbr />{{
              project.fullName.split('/')[1]
            }}</a
          >
        </h2>
        <span
          v-if="highlightBadge"
          class="presence-badge"
          :class="`presence-${highlightBadge.tone}`"
          >{{ highlightBadge.label }}</span
        >
      </div>
      <p v-if="project.insight || project.description" class="excerpt">
        <span class="origin">{{
          project.insight
            ? project.insightStatus === 'STALE'
              ? '沿用旧解读'
              : 'AI 解读'
            : 'GitHub 简介'
        }}</span>
        {{ project.insight?.definition ?? project.description }}
      </p>
      <div class="meta-tags">
        <span
          v-if="project.insight"
          class="category"
          :style="categoryPillStyle(project.insight.category)"
          >{{ categoryLabel(project.insight.category) }}</span
        >
        <span
          class="language"
          :style="{ '--lang-color': languageColor(project.primaryLanguage) }"
          >{{ project.primaryLanguage ?? '语言未知' }}</span
        >
        <span
          v-if="project.risingStar"
          class="rising-pill"
          :title="risingStarTitle"
          :aria-label="risingStarTitle"
          >✦ 潜力新星</span
        >
      </div>
    </div>
    <div class="metrics">
      <span class="stars" role="img" :aria-label="`本期新增星标：${trendNumber(project.starsAdded)}`"
        ><ElIcon aria-hidden="true"><StarFilled /></ElIcon
        >{{ project.starsAdded === null ? '—' : '+' + trendNumber(project.starsAdded) }}</span
      >
      <span v-if="streakBadge" class="streak-meta">
        {{ streakBadge.label }}
        <span
          v-if="streakBadge.rankRise"
          class="rank-rise"
          :aria-label="`较上期排名上升 ${streakBadge.rankRise.slice(1)} 位`"
          >{{ streakBadge.rankRise }}</span
        >
      </span>
    </div>
  </article>
</template>
<style scoped>
.entry {
  position: relative;
  display: grid;
  grid-template-columns: 42px minmax(0, 1fr) auto;
  align-items: start;
  gap: 16px;
  margin-inline: -10px;
  padding: 17px 10px;
  border-radius: 10px;
  border-bottom: 1px solid var(--st-line);
  transition: background-color 0.14s ease;
  /* 视口外条目延迟精细排版与绘制，降低首次挂载 25 条日报的布局峰值；旧浏览器静默降级。 */
  content-visibility: auto;
  contain-intrinsic-size: auto 128px;
}
.entry:hover {
  background: var(--st-card-soft);
}
.rank {
  color: var(--st-muted);
  font:
    italic 21px/1.5 Georgia,
    serif;
}
.summary {
  min-width: 0;
  overflow-wrap: anywhere;
}
.title-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
}
h2 {
  font-size: clamp(18px, 2.4vw, 24px);
  line-height: 1.32;
  margin: 0;
  letter-spacing: -0.035em;
}
.org {
  color: var(--st-muted);
  font-weight: 450;
}
/* Stretched-link 让整张日刊条目可点且保留原生 <a> 语义、中键新标签页与键盘焦点。 */
h2 a::after {
  content: '';
  position: absolute;
  inset: 0;
  border-radius: 10px;
}
h2 a:hover,
h2 a:focus-visible {
  text-decoration: underline;
  text-underline-offset: 4px;
  color: var(--st-accent);
}
h2 a:focus-visible {
  outline: none;
}
h2 a:focus-visible::after {
  box-shadow: inset 0 0 0 2px var(--st-accent);
}
.excerpt {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  color: var(--st-muted);
  margin: 6px 0 0;
  line-height: 1.55;
  font-size: 14px;
}
.origin {
  color: var(--st-pill-ink);
  font-size: 11px;
  font-weight: 700;
  margin-right: 4px;
}
.meta-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  margin-top: 7px;
}
.language {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--st-muted);
  white-space: nowrap;
}
.category {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
  white-space: nowrap;
  flex-shrink: 0;
}
.rising-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 11.5px;
  font-weight: 650;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid var(--st-line);
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
  white-space: nowrap;
  flex-shrink: 0;
}
.presence-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  font-weight: 650;
  line-height: 1.3;
  padding: 2px 8px;
  border-radius: 999px;
  border: 1px solid transparent;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  flex-shrink: 0;
}
.presence-new-top {
  background: var(--st-bad-bg);
  border-color: transparent;
  color: var(--st-bad-ink);
}
.presence-new {
  background: var(--st-teal-bg);
  border-color: transparent;
  color: var(--st-teal-ink);
}
.presence-returning {
  background: var(--st-violet-bg);
  border-color: transparent;
  color: var(--st-violet-ink);
}
.metrics {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 5px;
  flex-shrink: 0;
}
.streak-meta {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  line-height: 1.3;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.rank-rise {
  color: var(--st-good-ink);
  font-weight: 700;
}
.language::before {
  content: '';
  width: 8px;
  height: 8px;
  background: var(--lang-color, #6e7f8d);
  box-shadow: inset 0 0 0 1px rgba(20, 47, 70, 0.16);
  border-radius: 50%;
}
.stars {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--st-star-ink);
  background: var(--st-star-bg);
  border: 1px solid transparent;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  font-size: 14px;
  padding: 5px 10px;
  border-radius: 9px;
  white-space: nowrap;
}
.stars .el-icon {
  color: var(--st-star-ink);
}
@media (max-width: 620px) {
  .entry {
    grid-template-columns: 26px minmax(0, 1fr) auto;
    gap: 8px;
    margin-inline: -6px;
    padding: 14px 6px;
  }
  .rank {
    font-size: 17px;
  }
  .summary {
    display: contents;
  }
  .title-line {
    grid-column: 2 / -1;
    gap: 5px 8px;
  }
  .excerpt {
    grid-column: 2 / -1;
    margin: 0;
  }
  .meta-tags {
    grid-column: 2;
    align-self: center;
    margin: 0;
  }
  .metrics {
    grid-column: 3;
    align-self: center;
    gap: 3px;
  }
  .stars {
    font-size: 12px;
    padding: 4px 8px;
  }
  .streak-meta {
    font-size: 11px;
  }
}
</style>

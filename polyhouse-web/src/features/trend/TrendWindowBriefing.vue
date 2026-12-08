<script setup lang="ts">
import { computed } from 'vue'
import { ElIcon } from 'element-plus'
import { TopRight } from '@element-plus/icons-vue'
import type {
  TrendBriefing,
  TrendBriefingEvidenceRepo,
  TrendBriefingSignalType,
} from '../../api/trend'
import { shortTrendDate, trendTime } from './presentation'

interface Props {
  /** 7 日风口简报只读视图；未生成（ABSENT）或加载失败时为 null，绝不展示空态占位噪音。 */
  briefing: TrendBriefing | null
  /** 为窗口内任意历史有效上榜日的证据仓库生成站内中文精读链接，保持中键/键盘新开标签页自然工作。 */
  resolveDetailHref: (fullName: string, targetDate?: string) => string
}

interface Emits {
  openProject: [event: MouseEvent, fullName: string, targetDate?: string]
}

const props = defineProps<Props>()
const emit = defineEmits<Emits>()

const ready = computed(() => props.briefing?.status === 'READY')
const isLimited = computed(() => props.briefing?.sampleStatus === 'LIMITED')
const inheritedDate = computed(() => props.briefing?.inheritedFromDate ?? null)

function detailTargetDate(repo: TrendBriefingEvidenceRepo): string | null {
  if (repo.latestAppearedDate) return repo.latestAppearedDate
  if (repo.inAnchorDay && props.briefing?.anchorDate) return props.briefing.anchorDate
  return null
}

function signalLabel(type: TrendBriefingSignalType): string {
  if (type === 'CONCENTRATION') return '多仓聚集'
  if (type === 'RECURRING') return '持续霸榜'
  return '新苗头'
}

function themeNumber(index: number): string {
  return String(index + 1).padStart(2, '0')
}
</script>

<template>
  <section v-if="ready && briefing" class="briefing-card" aria-labelledby="briefing-headline">
    <div class="briefing-meta">
      <div class="meta-pills">
        <span class="ai-pill">
          <svg
            class="spark-icon"
            viewBox="0 0 16 16"
            width="13"
            height="13"
            fill="currentColor"
            aria-hidden="true"
          >
            <path d="M8 1.2 9.7 6.3 14.8 8 9.7 9.7 8 14.8 6.3 9.7 1.2 8 6.3 6.3 8 1.2Z" />
          </svg>
          AI 风口速览
        </span>
        <!-- 满样本天数已在页眉展示，此处仅在有限样本时补充轻提示，避免重复标签。 -->
        <span v-if="isLimited" class="sample-note">· 有限样本</span>
        <span
          v-if="inheritedDate"
          class="inherited-pill"
          :title="`本期榜单未变动且 10 日有效样本集合与 ${inheritedDate} 完全一致，零费用直接沿用该期风口简报。`"
        >
          与 {{ shortTrendDate(inheritedDate) }} 样本一致 · 沿用
        </span>
      </div>
      <span v-if="briefing.generatedAt" class="generated-at">
        生成于 {{ trendTime(briefing.generatedAt) }}（北京时间）
      </span>
    </div>

    <p v-if="briefing.stale" class="stale-banner" role="status">
      基于较早日报快照生成，最新日报变动尚未重新综合，以下仍可结合下方实时 7 日统计核对。
    </p>

    <div class="briefing-lead">
      <h3 id="briefing-headline" class="headline">{{ briefing.headline }}</h3>
      <p class="overview">{{ briefing.overview }}</p>
    </div>

    <!-- 2～3 条风向采用完全一致的等宽单列排版，并按风口信号语义轻度着色区分性质。 -->
    <div class="theme-list">
      <article
        v-for="(theme, index) in briefing.themes"
        :key="theme.title"
        class="theme-item"
        :class="theme.signalType.toLowerCase()"
      >
        <div class="theme-head">
          <div class="theme-heading">
            <span class="theme-index" aria-hidden="true">{{ themeNumber(index) }}</span>
            <h4 class="theme-title">{{ theme.title }}</h4>
          </div>
          <span class="signal-tag" :class="theme.signalType.toLowerCase()">
            {{ signalLabel(theme.signalType) }}
          </span>
        </div>
        <p class="theme-summary">{{ theme.summary }}</p>
        <div class="evidence-row" aria-label="实名证据仓库">
          <span class="evidence-label">代表仓库</span>
          <div class="evidence-links">
            <template v-for="repo in theme.evidenceRepos" :key="repo.fullName">
              <span v-if="detailTargetDate(repo)" class="repo-chip-group">
                <a
                  class="repo-link in-site"
                  :href="resolveDetailHref(repo.fullName, detailTargetDate(repo) ?? undefined)"
                  @click="
                    emit('openProject', $event, repo.fullName, detailTargetDate(repo) ?? undefined)
                  "
                >
                  {{ repo.fullName }}
                  <span v-if="!repo.inAnchorDay" class="edition-tag">
                    {{ shortTrendDate(detailTargetDate(repo) ?? '') }} 期
                  </span>
                </a>
                <a
                  class="repo-ext-icon"
                  :href="repo.repoUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  :aria-label="`在 GitHub 打开 ${repo.fullName}`"
                  :title="`在 GitHub 打开 ${repo.fullName}`"
                >
                  <ElIcon aria-hidden="true"><TopRight /></ElIcon>
                </a>
              </span>
              <a
                v-else
                class="repo-link external"
                :href="repo.repoUrl"
                target="_blank"
                rel="noopener noreferrer"
              >
                {{ repo.fullName }}
                <ElIcon aria-hidden="true"><TopRight /></ElIcon>
              </a>
            </template>
          </div>
        </div>
      </article>
    </div>

    <!-- 冷静边界提醒默认折叠在简报底部，带明确展开指示箭头，保持主阅读流清爽。 -->
    <details v-if="briefing.watchouts.length" class="watchouts">
      <summary class="watchout-summary">边界提醒（{{ briefing.watchouts.length }} 条）</summary>
      <ul>
        <li v-for="line in briefing.watchouts" :key="line">{{ line }}</li>
      </ul>
    </details>
  </section>
</template>

<style scoped>
.briefing-card {
  margin: 0 0 34px;
  padding: clamp(22px, 2.8vw, 30px);
  background: var(--st-card);
  border: 1px solid var(--st-line);
  border-radius: 16px;
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.06);
}

.briefing-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 14px;
}

.meta-pills {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.ai-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  border-radius: 999px;
  /* 星夜靛紫微渐变呼应月夜横幅夜空色调，与海蓝页面融洽并彻底区分黄色星标。 */
  background: var(--st-signal-bg);
  border: 1px solid var(--st-line);
  color: var(--st-violet-ink);
  font-size: 12px;
  font-weight: 600;
}

.spark-icon {
  color: var(--st-violet-ink);
  flex: none;
}

.sample-note {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--st-warn-ink);
}

.inherited-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--st-card-soft);
  border: 1px solid var(--st-line);
  color: var(--st-muted);
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.generated-at {
  font-size: 12px;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
}

.stale-banner {
  margin: 14px 0 0;
  padding: 10px 14px;
  border-radius: 10px;
  background: var(--st-warn-bg);
  border: 1px solid var(--st-line);
  color: var(--st-warn-ink);
  font-size: 13px;
  line-height: 1.55;
}

.briefing-lead {
  margin-top: 18px;
}

.headline {
  margin: 0 0 10px;
  font-family: var(--ph-font);
  font-size: clamp(20px, 2.2vw, 24px);
  font-weight: 600;
  line-height: 1.42;
  letter-spacing: -0.015em;
  color: var(--st-ink-deep);
  text-wrap: balance;
  overflow-wrap: anywhere;
}

.overview {
  margin: 0;
  max-width: 82ch;
  color: var(--st-ink);
  font-size: 14.5px;
  line-height: 1.76;
  overflow-wrap: anywhere;
}

.theme-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
  margin-top: 22px;
}

.theme-item {
  display: flex;
  flex-direction: column;
  gap: 11px;
  padding: 18px 20px;
  border: 1px solid var(--st-line);
  border-radius: 14px;
  background: var(--st-card-soft);
  min-width: 0;
}

.theme-item.recurring {
  background: var(--st-card-soft);
  border-color: var(--st-line);
}

.theme-item.emerging {
  background: var(--st-card-soft);
  border-color: var(--st-line);
}

.theme-item.concentration {
  background: var(--st-card-soft);
  border-color: var(--st-line);
}

.theme-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
}

.theme-heading {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.theme-index {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--st-card-hover);
  color: var(--st-ink);
  font-size: 11.5px;
  font-weight: 700;
  line-height: 1.35;
  font-variant-numeric: tabular-nums;
  flex: none;
}

.theme-item.recurring .theme-index {
  background: var(--st-teal-bg);
  color: var(--st-teal-ink);
}

.theme-item.emerging .theme-index {
  background: var(--st-violet-bg);
  color: var(--st-violet-ink);
}

.theme-item.concentration .theme-index {
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
}

.theme-title {
  margin: 0;
  font-size: 16px;
  font-weight: 650;
  color: var(--st-ink-deep);
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.signal-tag {
  flex: none;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}

.signal-tag.concentration {
  background: var(--st-pill-bg);
  color: var(--st-pill-ink);
}

.signal-tag.recurring {
  background: var(--st-teal-bg);
  color: var(--st-teal-ink);
}

.signal-tag.emerging {
  background: var(--st-violet-bg);
  color: var(--st-violet-ink);
}

.theme-summary {
  margin: 0;
  color: var(--st-ink);
  font-size: 14px;
  line-height: 1.74;
  overflow-wrap: anywhere;
}

.evidence-row {
  padding-top: 10px;
  border-top: 1px dashed var(--st-line);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
}

.evidence-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--st-muted);
  flex: none;
}

.evidence-links {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.repo-chip-group {
  display: inline-flex;
  align-items: stretch;
  max-width: 100%;
  border-radius: 999px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
  overflow: hidden;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}

.repo-chip-group:hover {
  border-color: var(--st-accent);
}

.repo-chip-group .repo-link {
  border: 0;
  border-radius: 0;
  box-shadow: none;
  background: transparent;
  padding-right: 8px;
}

.edition-tag {
  margin-left: 4px;
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--st-card-soft);
  color: var(--st-muted);
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.repo-ext-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 0 9px 0 6px;
  border-left: 1px solid var(--st-line);
  color: var(--st-muted);
  text-decoration: none;
  transition:
    background-color 0.16s ease,
    color 0.16s ease;
}

.repo-ext-icon:hover {
  background: var(--st-card-hover);
  color: var(--st-ink-deep);
}

.repo-link {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid var(--st-line);
  background: var(--st-card);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
  color: var(--st-link);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.35;
  text-decoration: none;
  overflow-wrap: anywhere;
  transition:
    background-color 0.16s ease,
    border-color 0.16s ease;
}

.repo-link:hover {
  background: var(--st-card-hover);
  border-color: var(--st-accent);
  color: var(--st-ink-deep);
}

.repo-link:active {
  border-color: var(--st-ink-deep);
}

.watchouts {
  margin-top: 18px;
  padding-top: 10px;
  border-top: 1px solid var(--st-line);
  font-size: 13px;
  color: var(--st-muted);
}

.watchout-summary {
  width: fit-content;
  max-width: 100%;
  min-height: 44px;
  display: inline-flex;
  align-items: center;
  padding: 6px 10px 6px 4px;
  border-radius: 8px;
  cursor: pointer;
  font-size: 12.5px;
  font-weight: 650;
  color: var(--st-muted);
  font-variant-numeric: tabular-nums;
  list-style: none;
  transition:
    background-color 0.16s ease,
    color 0.16s ease;
}

.watchout-summary::-webkit-details-marker {
  display: none;
}

.watchout-summary::before {
  content: '▸';
  display: inline-block;
  margin-right: 7px;
  color: var(--st-muted);
  transition: transform 0.16s ease;
}

.watchouts[open] .watchout-summary::before {
  transform: rotate(90deg);
}

.watchout-summary:hover {
  background: var(--st-card-hover);
  color: var(--st-ink-deep);
}

.watchouts ul {
  margin: 6px 0 4px;
  padding-left: 20px;
  line-height: 1.68;
}

.watchouts li + li {
  margin-top: 4px;
}

@media (max-width: 620px) {
  .briefing-card {
    padding: 18px 16px;
    margin-bottom: 26px;
  }

  .theme-item {
    padding: 16px 14px;
  }
}
</style>

<script setup lang="ts">
import { computed } from 'vue'
import { ElIcon } from 'element-plus'
import { TopRight, StarFilled } from '@element-plus/icons-vue'
import type { TrendProject, TrendReport } from '../../api/trend'
import TrendRepoHistoryCard from './TrendRepoHistoryCard.vue'
import { languageColor } from './languageColors'
import {
  categoryLabel,
  categoryPillStyle,
  insightLabel,
  insightReasonLabel,
  risingStarDetail,
  trendNumber,
  trendParagraphs,
  trendTime,
} from './presentation'

interface Props {
  /** 日报内的仓库快照，同名仓库在不同期次可有不同解读。 */
  project: TrendProject
  /** 期号和采集时间随快照展示，避免误读为实时数据。 */
  report: TrendReport
  /** 生成历史某期站内精读链接，供右侧上榜轨迹卡直达历史期号。 */
  resolveHistoryHref?: (targetDate: string, targetFullName: string) => string
  /** 仅屋主账号可见就地「屏蔽此仓库」入口。 */
  isOwner?: boolean
}
interface Emits {
  openHistoryDate: [event: MouseEvent, targetDate: string, targetFullName: string]
  requestBlock: [project: TrendProject]
}
const props = withDefaults(defineProps<Props>(), {
  isOwner: false,
})
const emit = defineEmits<Emits>()
const risingStarTitle = computed(() =>
  props.project.risingStar
    ? risingStarDetail(props.project.totalStars, props.project.starsAdded)
    : '',
)
const insight = computed(() => props.project.insight)
const usageParagraphs = computed(() =>
  insight.value ? trendParagraphs(insight.value.painPoint) : [],
)
/** 仅当存在原始简介且译文与原文不同时展示双语参考译文，避免中文原简介重复显示。 */
const descriptionZh = computed(() => {
  const raw = props.project.description?.trim()
  const translated = insight.value?.descriptionZh?.trim()
  if (!raw || !translated || translated === raw) return null
  return translated
})
const readmeLabels: Record<string, string> = {
  AVAILABLE: '本期已取得',
  MISSING: '仓库未提供',
  UNAVAILABLE: '本期未取得',
}
const facts = computed(() => {
  const rows: [string, string][] = [
    ['总星标', trendNumber(props.project.totalStars)],
    ['Fork', trendNumber(props.project.forksCount)],
    ['主语言', props.project.primaryLanguage ?? '未知'],
    ['许可证', props.project.license ?? '未识别'],
    ['README', readmeLabels[props.project.readmeStatus] ?? '未知'],
    [
      '归档状态',
      props.project.archived === null ? '未知' : props.project.archived ? '已归档' : '未归档',
    ],
  ]
  // 仅在存在 AI 解读时将模型名并入快照列表末行，避免在正文区额外堆叠折叠控件。
  const model = insight.value?.model?.trim()
  if (model) rows.push(['解读模型', model])
  return rows
})
</script>
<template>
  <article class="story" :key="project.fullName">
    <header class="story-head">
      <p class="dateline">
        <em>StarTide</em> {{ report.periodKey }}
        <span class="story-rank">日榜第 {{ project.rankNum }} 名</span>
        <span
          v-if="insight"
          class="story-category"
          :style="categoryPillStyle(insight.category)"
          >{{ categoryLabel(insight.category) }}</span
        >
        <span
          v-if="project.risingStar"
          class="rising-pill"
          :title="risingStarTitle"
          :aria-label="risingStarTitle"
          >✦ 潜力新星</span
        >
      </p>
      <h1 tabindex="-1">
        <small>{{ project.fullName.split('/')[0] }}/</small><wbr />{{
          project.fullName.split('/')[1]
        }}
      </h1>
      <a class="repo" :href="project.repoUrl" target="_blank" rel="noopener noreferrer"
        >在 GitHub 查看 <ElIcon aria-hidden="true"><TopRight /></ElIcon
      ></a>
    </header>
    <div class="spread">
      <div class="copy">
        <template v-if="insight">
          <header class="lede">
            <strong>{{
              project.insightStatus === 'ANALYZED'
                ? '本期 AI 解读'
                : 'AI · ' + insightLabel(project.insightStatus)
            }}</strong>
            <small v-if="project.insightStatus === 'REUSED'">
              本期于 {{ trendTime(report.capturedAt) }} 核对资料，原稿生成于
              {{ trendTime(insight.analyzedAt) }}（北京时间）
            </small>
            <small v-else-if="project.insightStatus === 'STALE'"
              >原生成于 {{ trendTime(insight.analyzedAt) }}（北京时间）</small
            >
            <small v-if="project.insightStatus === 'STALE' && project.insightReason">
              {{ insightReasonLabel(project.insightReason) }}
            </small>
            <p>{{ insight.definition }}</p>
          </header>
          <section class="usage-body">
            <h2>它能帮你做什么</h2>
            <p v-for="(paragraph, i) in usageParagraphs" :key="i">{{ paragraph }}</p>
          </section>
          <section v-if="insight.highlights.length">
            <h2>技术亮点</h2>
            <ul>
              <li v-for="(line, i) in insight.highlights" :key="i">{{ line }}</li>
            </ul>
          </section>
          <section v-if="insight.trendSignal" class="trend-signal">
            <div class="signal-head">
              <h2>技术风向观察</h2>
              <span class="signal-badge">AI 趋势解读</span>
            </div>
            <p>{{ insight.trendSignal }}</p>
          </section>
          <section v-if="insight.comparison">
            <h2>同类差异</h2>
            <p>{{ insight.comparison }}</p>
          </section>
          <section v-if="insight.documentedLimitations.length">
            <h2>项目文档明确的限制</h2>
            <ul>
              <li v-for="(line, i) in insight.documentedLimitations" :key="i">{{ line }}</li>
            </ul>
          </section>
          <section v-if="insight.inferredRisks.length">
            <h2>AI 推测的风险</h2>
            <ul>
              <li v-for="(line, i) in insight.inferredRisks" :key="i">{{ line }}</li>
            </ul>
          </section>
        </template>
        <section class="original">
          <h2>GitHub 原始简介</h2>
          <template v-if="project.description">
            <p class="original-raw">{{ project.description }}</p>
            <div v-if="descriptionZh" class="original-zh">
              <span class="original-zh-label">参考译文</span>
              <p class="original-zh-text">{{ descriptionZh }}</p>
            </div>
          </template>
          <p v-else>仓库未提供简介。</p>
        </section>
        <p v-if="!insight" class="note">
          {{
            project.insightReason
              ? insightReasonLabel(project.insightReason)
              : insightLabel(project.insightStatus)
          }}
        </p>
      </div>
      <aside aria-label="本期仓库资料">
        <h2>仓库快照</h2>
        <div class="gain">
          <span>本期新增星标</span
          ><strong
            ><ElIcon aria-hidden="true"><StarFilled /></ElIcon
            >{{
              project.starsAdded === null ? '未知' : '+' + trendNumber(project.starsAdded)
            }}</strong
          >
        </div>
        <dl>
          <template v-for="[label, value] in facts" :key="label"
            ><dt>{{ label }}</dt>
            <dd>
              <span
                v-if="label === '主语言'"
                class="lang-dot"
                aria-hidden="true"
                :style="{ backgroundColor: languageColor(project.primaryLanguage) }"
              />{{ value }}
            </dd></template
          >
        </dl>
        <p class="note">采集于 {{ trendTime(report.capturedAt) }}（北京时间）</p>
        <TrendRepoHistoryCard
          :full-name="project.fullName"
          :repository-id="project.repositoryId"
          :current-date="report.periodKey"
          :resolve-date-href="resolveHistoryHref"
          @open-date="(event, date, name) => emit('openHistoryDate', event, date, name)"
        />
        <div v-if="isOwner" class="owner-mod-bar">
          <button type="button" class="owner-block-link" @click="emit('requestBlock', project)">
            屏蔽此仓库
          </button>
        </div>
      </aside>
    </div>
  </article>
</template>
<style scoped>
.story {
  overflow-wrap: anywhere;
}
.story-head {
  position: relative;
  border-top: 2px solid var(--st-line-strong);
  border-bottom: 1px solid var(--st-line);
  padding: clamp(14px, 2.6vw, 24px) clamp(16px, 3vw, 28px);
  background: var(--st-card-soft);
}
.dateline {
  margin: 0;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  font-size: 12.5px;
  color: var(--st-muted);
}
.dateline em {
  color: var(--st-ink-deep);
  font:
    italic 17px Georgia,
    serif;
}
.story-rank {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--st-star-bg);
  color: var(--st-star-ink);
  font-size: 11.5px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  flex: none;
}
.story-category {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
  flex: none;
}
.rising-pill {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 9px;
  border-radius: 999px;
  border: 1px solid var(--st-line);
  background: var(--st-warn-bg);
  color: var(--st-warn-ink);
  font-size: 11.5px;
  font-weight: 650;
  white-space: nowrap;
  flex: none;
}
.story-head h1 {
  width: fit-content;
  max-width: 100%;
  font-size: clamp(24px, 3vw, 34px);
  letter-spacing: -0.025em;
  line-height: 1.2;
  margin: 10px 0 4px;
}
h1 small {
  display: inline;
  font-size: 0.72em;
  margin-inline-end: 2px;
  font-weight: 500;
  color: var(--st-muted);
  letter-spacing: 0;
}
.repo {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--st-link);
  font-weight: 650;
  min-height: 44px;
  text-decoration: underline;
  text-underline-offset: 4px;
}
.spread {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(268px, 31%);
  gap: clamp(20px, 5vw, 64px);
  margin-top: 22px;
}
.copy {
  min-width: 0;
}
.copy p,
li {
  line-height: 1.8;
  margin: 5px 0;
}
.usage-body p + p {
  margin-top: 12px;
}
.copy h2,
aside h2 {
  font-size: 20px;
  margin: 0 0 8px;
}
.copy section {
  margin-bottom: 24px;
}
.copy > :last-child {
  margin-bottom: 0;
}
.trend-signal {
  padding: 16px 0;
  border-top: 1px solid var(--st-line);
  border-bottom: 1px solid var(--st-line);
  background: transparent;
}
/* 无限制与风险小节时「技术风向观察」底线紧邻原始简介，去掉重复顶线并收紧间距。 */
.trend-signal + .original {
  border-top: 0;
  padding-top: 0;
  margin-top: -8px;
}
.signal-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 10px;
  margin-bottom: 8px;
}
.signal-head h2 {
  margin: 0;
}
.signal-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 9px;
  border: 1px solid var(--st-line);
  border-radius: 999px;
  background: var(--st-signal-bg);
  color: var(--st-violet-ink);
  font-size: 11.5px;
  font-weight: 600;
  line-height: 1.5;
}
.lede {
  padding: 14px 20px;
  border-inline-start: 4px solid var(--st-good-ink);
  background: var(--st-good-bg);
  margin-bottom: 25px;
}
.lede strong,
.note,
.lede small {
  color: var(--st-muted);
  font-size: 13px;
}
.lede small {
  display: block;
}
.lede p {
  font-size: clamp(18px, 2.2vw, 23px);
  font-weight: 600;
  line-height: 1.55;
  color: var(--st-ink-deep);
}
ul {
  padding-left: 1.4em;
  margin: 0;
}
li::marker {
  color: var(--st-accent);
}
.original {
  border-top: 1px solid var(--st-line);
  padding-top: 18px;
}
/* 无解读时原始简介位于正文首块，上方已有报头底线，避免相邻双线。 */
.original:first-child {
  border-top: 0;
  padding-top: 0;
}
.original-raw {
  color: var(--st-muted);
}
.original-zh {
  margin: 12px 0 0;
  padding: 2px 0 2px 13px;
  border-left: 2px solid var(--st-line-strong);
}
.original-zh-label {
  display: block;
  margin: 0 0 3px;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.03em;
  line-height: 1.4;
  color: var(--st-muted);
}
.copy .original-zh-text {
  margin: 0;
  color: var(--st-ink);
}
aside {
  align-self: start;
  background: var(--st-card);
  border: 1px solid var(--st-line);
  border-radius: 14px;
  padding: 20px;
}
.gain {
  background: var(--st-star-bg);
  border-radius: 8px;
  padding: 12px;
  margin: 14px 0;
  display: grid;
  gap: 3px;
  color: var(--st-star-ink);
}
.gain span {
  font-size: 12px;
}
.gain strong {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 25px;
}
dl {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 8px 12px;
  margin: 8px 0;
  font-size: 14px;
}
dt {
  color: var(--st-muted);
}
dd {
  margin: 0;
  font-weight: 600;
}
aside dd {
  text-align: right;
}
.lang-dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  margin-right: 6px;
  border-radius: 50%;
  vertical-align: middle;
  box-shadow: inset 0 0 0 1px rgba(20, 47, 70, 0.16);
}
.note {
  margin: 16px 0 0;
}
.owner-mod-bar {
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px dashed var(--st-line);
  display: flex;
  justify-content: flex-end;
}
.owner-block-link {
  display: inline-flex;
  align-items: center;
  min-height: 34px;
  padding: 0 10px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--st-muted);
  font-family: inherit;
  font-size: 12.5px;
  font-weight: 550;
  cursor: pointer;
  transition:
    background-color 0.14s ease,
    border-color 0.14s ease,
    color 0.14s ease;
}
.owner-block-link:hover {
  background: var(--st-bad-bg);
  color: var(--st-bad-ink);
}
.owner-block-link:active {
  border-color: var(--st-bad-ink);
}
.owner-block-link:focus-visible {
  outline: none;
  border-color: var(--st-bad-ink);
  box-shadow: inset 0 0 0 1px var(--st-bad-ink);
}
@media (max-width: 860px) {
  /* 窄屏按自然文档流先读完 AI 完整正文与原始简介，再看底部仓库快照与历史轨迹，避免把正文劈成两段。 */
  .spread {
    display: flex;
    flex-direction: column;
    gap: 22px;
    margin-top: 18px;
  }
  aside {
    width: 100%;
  }
}
</style>

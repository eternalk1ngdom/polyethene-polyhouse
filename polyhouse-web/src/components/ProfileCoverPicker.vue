<script setup lang="ts">
import { computed, nextTick, ref, shallowRef, watch, onBeforeUnmount, onMounted } from 'vue'
import { Picture } from '@element-plus/icons-vue'
import { ElButton, ElDialog, ElIcon } from 'element-plus'
import {
  coverNames,
  readCovers,
  changeCover,
  type CoverCatalog,
  type CoverKey,
  type CoverItem,
} from '../api/profileCovers'
import { useServiceWakeReadyEpoch } from '../stores/useServiceWakeStore'
import { useUserStore } from '../stores/useUserStore'
import { useUserGrowthStore } from '../stores/useUserGrowthStore'
import LocalCoverEditor from './LocalCoverEditor.vue'
import {
  deleteLocalCover,
  enableLocalCover,
  localCoverChannel,
  readLocalCover,
  saveLocalCover,
  type LocalProfileCover,
} from '../utils/localProfileCover'
import { writeLocalCoverHint, writeOfficialCoverHint } from '../utils/profileCoverHint'

interface Props {
  accountId: string
}
interface Emits {
  applied: [key: CoverKey]
  local: [images: { desktop: string; mobile: string } | null]
}
const props = defineProps<Props>()
const emit = defineEmits<Emits>()
const user = useUserStore()
const growth = useUserGrowthStore()
const catalog = ref<CoverCatalog>()
const visible = ref(false)
const picked = ref<CoverKey>('window')
const item = computed(() => catalog.value?.covers.find((entry) => entry.key === picked.value))
const confirm = ref(false)
const busy = ref(false)
const ready = ref(false)
const error = ref('')
const localCover = shallowRef<LocalProfileCover | null>(null)
const localError = ref('')
const localBusy = ref(false)
const editing = ref(false)
const editorBusy = ref(false)
const confirmDelete = ref(false)
const editButton = ref<HTMLDivElement>()
const localEnabled = computed(() => localCover.value?.enabled === true)
const difference = computed(
  () => BigInt(catalog.value?.coins ?? '0') - BigInt(item.value?.price ?? 0),
)
const thumbs = import.meta.glob<string>('../assets/profile-*-closeup.webp', {
  eager: true,
  import: 'default',
})
let sequence = 0
let active = true
let localSequence = 0
let channel: BroadcastChannel | undefined
let imageUrls: { desktop: string; mobile: string } | null = null
type EligibilityTuple = readonly [
  string | undefined,
  string | undefined,
  number | undefined,
  number | undefined,
]
let lastEligibility: EligibilityTuple | undefined
let inFlightLoad:
  | { token: string; selectCurrent: boolean; promise: Promise<void> }
  | undefined
const accountId = props.accountId
const accountToken = user.token

function sameEligibility(left: EligibilityTuple, right: EligibilityTuple): boolean {
  return (
    left[0] === right[0] &&
    left[1] === right[1] &&
    left[2] === right[2] &&
    left[3] === right[3]
  )
}

function isCurrentAccount() {
  return (
    active &&
    user.isLoggedIn &&
    !user.requiresPasswordChange &&
    user.user?.id === accountId &&
    user.token === accountToken
  )
}

let lastLocalSignature: string | null = null

function localCoverSignature(saved: LocalProfileCover | null): string {
  if (!saved) return 'none'
  return `${saved.enabled ? '1' : '0'}:${saved.updatedAt ?? 0}:${saved.desktop.size}:${saved.mobile.size}`
}

function clearImageUrls() {
  if (!imageUrls) return
  URL.revokeObjectURL(imageUrls.desktop)
  URL.revokeObjectURL(imageUrls.mobile)
  imageUrls = null
}

function hasServerEquippedHint() {
  return user.user?.equippedCover !== undefined
}

async function loadLocal() {
  const request = ++localSequence
  try {
    const saved = await readLocalCover(accountId)
    if (!isCurrentAccount() || request !== localSequence) return
    const nextSignature = localCoverSignature(saved)
    const enabled = saved?.enabled === true
    writeLocalCoverHint(accountId, enabled)
    // 窗口回焦重读 IndexedDB 时若本地图内容与开关均未变化，复用既有 ObjectURL，避免卡面淡出闪白。
    if (lastLocalSignature === nextSignature && (!enabled || imageUrls !== null)) {
      localCover.value = saved
      localError.value = ''
      return
    }
    clearImageUrls()
    lastLocalSignature = nextSignature
    localCover.value = saved
    if (enabled && saved)
      imageUrls = {
        desktop: URL.createObjectURL(saved.desktop),
        mobile: URL.createObjectURL(saved.mobile),
      }
    emit('local', imageUrls)
    localError.value = ''
  } catch (reason) {
    if (!isCurrentAccount() || request !== localSequence) return
    clearImageUrls()
    lastLocalSignature = null
    localCover.value = null
    emit('local', null)
    localError.value =
      reason instanceof Error && reason.message.startsWith('请关闭')
        ? reason.message
        : '暂时无法读取此浏览器保存的本地图片，请重新打开卡面设置。'
  }
}

function refreshOnFocus() {
  if (!confirm.value && (!hasServerEquippedHint() || visible.value)) void load()
  void loadLocal()
}
onMounted(() => {
  window.addEventListener('focus', refreshOnFocus)
  if (typeof BroadcastChannel !== 'undefined') {
    channel = new BroadcastChannel(localCoverChannel)
    channel.onmessage = () => {
      void loadLocal()
    }
  }
  void loadLocal()
})
onBeforeUnmount(() => {
  active = false
  sequence++
  inFlightLoad = undefined
  channel?.close()
  clearImageUrls()
  window.removeEventListener('focus', refreshOnFocus)
})

watch(visible, (open) => {
  if (!open) {
    editing.value = false
    confirmDelete.value = false
  }
})

function endEditing() {
  editing.value = false
  editorBusy.value = false
  void nextTick(() => editButton.value?.querySelector('button')?.focus())
}

async function saveCustom(cover: LocalProfileCover) {
  if (!isCurrentAccount()) return
  try {
    await saveLocalCover(accountId, cover)
  } catch {
    throw new Error('无法保存本地图片，请检查浏览器的存储空间和权限后重试。')
  }
  if (!isCurrentAccount()) return
  await loadLocal()
  endEditing()
}

async function changeLocal(action: 'toggle' | 'delete') {
  if (localBusy.value || !isCurrentAccount()) return
  localBusy.value = true
  try {
    if (action === 'delete') await deleteLocalCover(accountId)
    else await enableLocalCover(accountId, !localEnabled.value)
    await loadLocal()
    confirmDelete.value = false
    if (action === 'delete')
      await nextTick(() => editButton.value?.querySelector('button')?.focus())
  } catch {
    localError.value =
      action === 'delete'
        ? '无法删除本地图片，请检查浏览器的存储权限后重试。'
        : '无法切换卡面，请检查浏览器的存储权限后重试。'
  } finally {
    localBusy.value = false
  }
}
function accept(data: CoverCatalog) {
  if (data.userId !== user.user?.id) throw new Error('卡面与当前账号不匹配')
  catalog.value = data
  writeOfficialCoverHint(data.userId, data.equipped)
  user.applyEquippedCover?.(accountToken, data.userId, data.equipped)
  emit('applied', data.equipped)
  ready.value = true
}
async function load(selectCurrent = false, force = false): Promise<void> {
  if (busy.value) return
  const token = user.token
  // 同一会话下若已有进行中的目录查询（如初始化、回焦与打开弹窗重叠），复用在途请求以减少多余行锁查询。
  if (!force && inFlightLoad && inFlightLoad.token === token) {
    if (selectCurrent) inFlightLoad.selectCurrent = true
    return inFlightLoad.promise
  }
  const seq = ++sequence
  ready.value = false
  confirm.value = false
  error.value = ''
  const tracker = { token, selectCurrent, promise: Promise.resolve() }
  const promise = (async () => {
    try {
      const data = await readCovers(token)
      if (!active || seq !== sequence || token !== user.token) return
      accept(data)
      if (tracker.selectCurrent) picked.value = data.equipped
    } catch {
      if (active && seq === sequence) error.value = '卡面暂时无法读取，请重试'
    } finally {
      if (inFlightLoad === tracker) inFlightLoad = undefined
    }
  })()
  tracker.promise = promise
  inFlightLoad = tracker
  return promise
}
watch(
  [
    () => user.user?.role,
    () => growth.summary?.rewardDate,
    () => growth.summary?.level,
    () => user.user?.level,
  ],
  (next) => {
    if (!lastEligibility) {
      lastEligibility = next
      // 新后端已在登录和 /api/auth/me 无锁捎带 equippedCover；弹窗未打开时跳过首入目录请求，避免与 /me、/growth 抢用户行锁。
      if (!hasServerEquippedHint() || visible.value) void load()
      return
    }
    // 成长商店刷新或失败期间会短暂清空 summary；若角色与用户等级未变，不把临时空值当作资格变更重查目录。
    if (
      next[1] === undefined &&
      next[2] === undefined &&
      next[0] === lastEligibility[0] &&
      next[3] === lastEligibility[3]
    ) {
      return
    }
    if (sameEligibility(next, lastEligibility)) return
    lastEligibility = next
    if (!hasServerEquippedHint() || visible.value) {
      void load()
    } else {
      // 弹窗关闭状态下资格变化仅作废旧目录快照，待下次打开弹窗再发权威目录请求。
      catalog.value = undefined
      ready.value = false
    }
  },
  { immediate: true },
)
const wakeReadyEpoch = useServiceWakeReadyEpoch()
// 云端后端冷启动唤醒就绪后，若官方卡面目录此前加载失败，自动静默补拉一次。
watch(wakeReadyEpoch, (epoch, previous) => {
  if (!epoch || epoch === previous) return
  if (error.value && !busy.value && user.isLoggedIn) {
    void load(visible.value, true)
  }
})
function open() {
  visible.value = true
  picked.value = catalog.value?.equipped ?? user.user?.equippedCover ?? 'window'
  void load(true)
  void loadLocal()
}
function pick(key: CoverKey) {
  picked.value = key
  confirm.value = false
}
function label(entry: CoverItem) {
  if (entry.key === catalog.value?.equipped) return localEnabled.value ? '账号官方卡面' : '使用中'
  if (entry.reason === 'coins') return entry.price + ' 枚硬币解锁'
  if (entry.reason === 'levelRequired') return 'Lv.3 解锁'
  return '可使用'
}
async function submit() {
  const data = catalog.value,
    choice = item.value
  if (!data || !choice || busy.value || !ready.value) return
  const purchase = choice.reason === 'coins'
  if (purchase && !confirm.value) {
    confirm.value = true
    return
  }
  const token = user.token
  busy.value = true
  sequence++
  inFlightLoad = undefined
  let reload = false
  try {
    const result = await changeCover(token, choice.key, purchase ? data.quoteVersion : undefined)
    if (!active || user.token !== token) return
    accept(result)
    confirm.value = false
    if (purchase) {
      user.applyCoverBalance(token, result.userId, result.coins)
      await growth.refreshAfterPurchase()
    } else visible.value = false
  } catch {
    if (active && user.token === token) reload = true
  } finally {
    busy.value = false
    if (reload) {
      await load(false, true)
      if (active && user.token === token) {
        if (ready.value && catalog.value) {
          user.applyCoverBalance(token, catalog.value.userId, catalog.value.coins)
          await growth.refreshAfterPurchase()
        }
        if (active && user.token === token && ready.value)
          error.value = '请核对最新卡面和余额后再操作'
      }
    }
  }
}
</script>

<template>
  <ElButton class="cover-trigger" @click="open"
    ><ElIcon><Picture /></ElIcon>更换卡面</ElButton
  >
  <ElDialog
    v-model="visible"
    title="更换卡面"
    class="profile-cover-dialog"
    width="min(560px, 92vw)"
    append-to-body
    :close-on-click-modal="!busy && !editorBusy"
    :close-on-press-escape="!busy && !editorBusy"
    :show-close="!busy && !editorBusy"
  >
    <LocalCoverEditor
      v-if="visible && editing"
      :save="saveCustom"
      @cancel="endEditing"
      @busy="editorBusy = $event"
    >
      <template #avatar><slot name="avatar" /></template>
    </LocalCoverEditor>
    <template v-else>
      <slot name="preview" :cover="picked" />
      <div class="choices">
        <button
          v-for="entry in catalog?.covers"
          :key="entry.key"
          type="button"
          :aria-pressed="picked === entry.key"
          :disabled="busy"
          @click="pick(entry.key)"
        >
          <img :src="thumbs['../assets/profile-' + entry.key + '-closeup.webp']" alt="" />
          <strong>{{ coverNames[entry.key] }}</strong
          ><span>{{ label(entry) }}</span>
        </button>
      </div>
      <p v-if="error" role="status">
        {{ error }} <ElButton size="small" :disabled="busy" @click="load(false, true)">重试</ElButton>
      </p>
      <template v-if="catalog && item">
        <p v-if="item.reason === 'levelRequired'">
          距离 Lv.3 还差 {{ item.missingExperience }} 经验
        </p>
        <p v-else-if="item.reason === 'coins'">
          余额 {{ catalog.coins }} 枚<span v-if="difference < 0n">，还差 {{ -difference }} 枚</span
          ><span v-else-if="confirm"
            >，本次花费 {{ item.price }} 枚，支付后剩 {{ difference }} 枚</span
          >
        </p>
        <ElButton
          type="primary"
          :loading="busy"
          :disabled="
            !ready ||
            picked === catalog.equipped ||
            item.reason === 'levelRequired' ||
            (item.reason === 'coins' && difference < 0n)
          "
          @click="submit"
        >
          {{
            picked === catalog.equipped
              ? localEnabled
                ? '账号官方卡面'
                : '使用中'
              : item.reason === 'coins'
                ? confirm
                  ? '确认支付'
                  : '解锁这张'
                : localEnabled
                  ? '设为账号官方卡面'
                  : '使用这张'
          }}
        </ElButton>
      </template>
      <section class="local-cover-settings" aria-labelledby="local-cover-heading">
        <h3 id="local-cover-heading">自定义卡面</h3>
        <p>本地图片只在当前浏览器中对你可见。清除网站数据后需重新选择。</p>
        <p v-if="localCover">当前浏览器显示：{{ localEnabled ? '本地图片' : '账号官方卡面' }}</p>
        <p v-if="localError" role="status">{{ localError }}</p>
        <div class="local-actions">
          <div ref="editButton">
            <ElButton :disabled="busy || localBusy" @click="editing = true">{{
              localCover ? '更换本地图片' : '选择本地图片'
            }}</ElButton>
          </div>
          <template v-if="localCover">
            <ElButton :disabled="localBusy" @click="changeLocal('toggle')">{{
              localEnabled ? '切换到官方卡面' : '使用本地图片'
            }}</ElButton>
            <ElButton :disabled="localBusy" @click="confirmDelete = true">删除本地图片</ElButton>
          </template>
        </div>
        <div v-if="confirmDelete && localCover" class="local-confirm">
          <p>删除此浏览器保存的卡面后，将显示账号官方卡面。设备上的原图会保留。</p>
          <div class="local-actions">
            <ElButton :disabled="localBusy" @click="confirmDelete = false">保留图片</ElButton>
            <ElButton type="danger" :loading="localBusy" @click="changeLocal('delete')"
              >确认删除</ElButton
            >
          </div>
        </div>
      </section>
    </template>
  </ElDialog>
</template>

<style scoped>
:global(.profile-cover-dialog) {
  --el-dialog-margin-top: 5vh;
  max-height: 90dvh;
  overflow: auto;
}
.local-cover-settings {
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid var(--el-border-color-light);
}
.local-cover-settings h3 {
  margin: 0;
  font-size: 15px;
}
.local-cover-settings p {
  margin: 8px 0;
  line-height: 1.5;
}
.local-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.local-actions :deep(.el-button) {
  margin: 0;
}
.local-confirm {
  margin-top: 12px;
}
.cover-trigger .el-icon {
  margin-right: 7px;
}
.choices {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin: 22px 0 16px;
}
.choices button {
  background: var(--ph-elevated);
  color: var(--ph-ink);
  border: 1px solid var(--ph-line);
  border-radius: 9px;
  padding: 4px;
  cursor: pointer;
}
.choices button:hover {
  background: var(--ph-soft);
}
.choices button[aria-pressed='true'] {
  border: 2px solid var(--ph-accent-strong);
  padding: 3px;
}
.choices img {
  width: 100%;
  height: 36px;
  object-fit: cover;
  border-radius: 5px;
}
.choices strong,
.choices span {
  display: block;
  margin: 4px 0;
}
</style>

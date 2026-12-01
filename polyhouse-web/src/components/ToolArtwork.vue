<script setup lang="ts">
import tideVoyage from '../assets/startide-voyage.webp'
import paperButterfly from '../assets/polyreplace-paper-butterfly.webp'
import accordionBook from '../assets/targetkb-accordion-book.webp'

/** 首页用入口类别选择装饰插画，链接的可访问名称由首页提供。 */
interface Props {
  kind: 'trend' | 'text' | 'image'
}
defineProps<Props>()

const covers = {
  trend: {
    image: tideVoyage,
    height: 600,
    label: 'GITHUB TRENDING',
    name: 'StarTide',
    caption: '每天，发现开源新星。',
  },
  text: {
    image: paperButterfly,
    height: 600,
    label: 'THE ART OF LESS REPETITION',
    name: 'PolyReplace',
    caption: '文字的事，简单一点。',
  },
  image: {
    image: accordionBook,
    height: 500,
    label: 'MAKE ROOM FOR THE PERFECT FIT',
    name: 'TargetKB',
    caption: '每一张，都刚刚好。',
  },
} as const
</script>

<template>
  <div class="artwork" :class="kind" aria-hidden="true">
    <span class="art-label">{{ covers[kind].label }}</span>
    <img
      class="illustration"
      :src="covers[kind].image"
      alt=""
      width="1200"
      :height="covers[kind].height"
      decoding="async"
    />
    <span class="art-caption"
      >{{ covers[kind].name }}<span>{{ covers[kind].caption }}</span></span
    >
  </div>
</template>

<style scoped>
.artwork {
  width: 100%;
  aspect-ratio: 1.65;
  min-height: 240px;
  position: relative;
  overflow: hidden;
  padding: 28px;
  color: var(--ph-ink);
}
.text {
  background: var(--ph-lilac-cover);
}
.image {
  background: var(--ph-peach-cover);
}
.trend {
  background: var(--star-tide-cover);
}
/* 暗色模式下在浪花底缘铺一层深海渐隐雾，使海浪自然沉入底部文字区；浅色模式为 none 不生效。 */
.trend::after {
  content: '';
  position: absolute;
  inset: 58% 0 0;
  background: var(--ph-trend-cover-fade, none);
  pointer-events: none;
  z-index: 1;
}
.art-label {
  font-size: 9px;
  letter-spacing: 1.5px;
  position: relative;
  z-index: 2;
}
.illustration {
  position: absolute;
  inset: 9% 0 auto;
  width: 100%;
  /* 窄双列先留出题签和按钮的高度，插画只占剩余空间。 */
  height: min(68%, calc(91% - 74px));
  pointer-events: none;
  filter: var(--ph-art-filter, none);
}
.trend .illustration {
  filter: var(--ph-trend-art-filter, none);
}
.image .illustration {
  filter: var(--ph-peach-art-filter, none);
}
.text .illustration,
.image .illustration {
  /* 保持插画原比例，避免不同宽度的卡面拉伸纸张折面。 */
  object-fit: contain;
}
.text .illustration {
  object-position: left center;
}
.image .illustration {
  /* 在题签和底部入口之间留出完整的折页轮廓。 */
  --art-top: max(9%, 54px);
  /* 书本略微下移，插画高度仍按原取景计算，避免移动时被缩小。 */
  top: calc(var(--art-top) + min(3%, 10px));
  height: min(68%, calc(100% - var(--art-top) - 74px));
}
@media (min-width: 1000px) {
  .text .illustration {
    /* 宽双列给纸蝶更多高度；窄双列沿用原位，避免飞行弧线穿过左上角题签。 */
    top: 4%;
    height: min(75%, calc(96% - 74px));
  }
}
.art-caption {
  position: absolute;
  bottom: 24px;
  left: 28px;
  z-index: 2;
  font-family: Georgia, serif;
  font-size: 17px;
  font-style: italic;
}
.art-caption > span {
  display: block;
  margin-top: 5px;
  font-family: var(--ph-font);
  font-style: normal;
  font-size: 10px;
}
@media (max-width: 760px) {
  .image .illustration {
    --art-top: max(9%, 45px);
  }
  .artwork {
    padding: 20px;
    aspect-ratio: 1.45;
  }
  .art-caption {
    bottom: 18px;
    left: 20px;
    font-size: 15px;
  }
  .art-caption > span {
    font-size: 9px;
  }
  .art-label {
    font-size: 7px;
    letter-spacing: 1px;
  }
}
</style>

<script setup lang="ts">
import tideVoyage from '../assets/startide-voyage.webp'
import paperButterfly from '../assets/polyreplace-paper-butterfly.webp'
import accordionBook from '../assets/targetkb-accordion-book.webp'

/** 首页用入口类别选择装饰插画，链接的可访问名称由首页提供。 */
interface Props {
  kind: 'trend' | 'text' | 'image'
  /** 首页顶部全宽精选卡采用横向撑满布局，不再固定小卡宽高比。 */
  featured?: boolean
}
withDefaults(defineProps<Props>(), { featured: false })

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
  <div class="artwork" :class="[kind, { featured }]" aria-hidden="true">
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
.artwork.featured {
  height: 100%;
  min-height: 270px;
  aspect-ratio: auto;
}
.text {
  background: var(--ph-lilac);
}
.image {
  background: var(--ph-peach);
}
.trend {
  background: var(--star-tide-cover, var(--st-sky));
}
.art-label {
  font-size: 9px;
  letter-spacing: 1.5px;
  position: relative;
  z-index: 1;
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
.text .illustration,
.image .illustration {
  /* 保持插画原比例，避免不同宽度的卡面拉伸纸张折面。 */
  object-fit: contain;
}
.trend .illustration {
  object-fit: cover;
}
.artwork.featured .illustration {
  inset: 0;
  height: 100%;
  object-fit: cover;
  opacity: 0.92;
}
.artwork.featured::after {
  content: '';
  position: absolute;
  inset: 0;
  background: linear-gradient(
    to top,
    rgba(13, 25, 38, 0.36) 0%,
    rgba(13, 25, 38, 0.04) 44%,
    transparent 74%
  );
  pointer-events: none;
}
.artwork.featured .art-label,
.artwork.featured .art-caption {
  position: relative;
  z-index: 1;
}
.artwork.featured .art-caption {
  position: absolute;
  color: #ffffff;
  text-shadow: 0 1px 10px rgba(10, 22, 36, 0.45);
}
.artwork.featured .art-label {
  display: inline-block;
  padding: 4px 10px;
  border-radius: 99px;
  background: var(--ph-art-badge-bg);
  color: var(--ph-art-badge-ink);
}
@media (max-width: 860px) {
  .artwork.featured {
    aspect-ratio: 1.65;
    min-height: 220px;
    height: auto;
  }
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

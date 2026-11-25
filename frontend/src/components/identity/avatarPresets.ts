import { Bird, Cat, Dog, Fish, Rabbit, Snail, Squirrel, Turtle } from '@lucide/vue'

export const avatarPresets = {
  avatar_01: { label: '小猫', icon: Cat, background: '#EAE8FF', color: '#5547AF' },
  avatar_02: { label: '小狗', icon: Dog, background: '#FFF0D5', color: '#9B581B' },
  avatar_03: { label: '小兔', icon: Rabbit, background: '#FFE8EF', color: '#A43B68' },
  avatar_04: { label: '小鸟', icon: Bird, background: '#E2F3FF', color: '#226590' },
  avatar_05: { label: '小鱼', icon: Fish, background: '#E0F9F3', color: '#1D7769' },
  avatar_06: { label: '小龟', icon: Turtle, background: '#E6F6DA', color: '#487427' },
  avatar_07: { label: '松鼠', icon: Squirrel, background: '#FFE9D9', color: '#A64C22' },
  avatar_08: { label: '蜗牛', icon: Snail, background: '#F2E7FF', color: '#74458E' },
} as const

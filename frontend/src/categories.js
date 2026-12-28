// Small-screen stand-ins for the topic names on the board (see CategoryLegend.vue for the key).

export const CATEGORY_ICONS = {
  Budapest: '🏛️',
  'Híres magyarok': '🌟',
  'Magyar gasztronómia': '🌶️',
  'Magyar hagyományok': '🌷',
  'Magyar irodalom': '📖',
  'Magyar kultúra': '🎭',
  'Magyar közmondások és szólások': '💬',
  'Magyar nyelv': '🔤',
  'Magyar tudósok és feltalálók': '💡',
  'Magyar történelem': '👑',
  'Magyar zene és film': '🎬',
  'Magyarország földrajza': '🏞️',
  Sport: '⚽',
  Természet: '🌿',
  'Tudomány és technika': '🔬',
  'Világ földrajza': '🌍',
  Világtörténelem: '📜',
  'Általános műveltség': '🧠',
}

/** A topic added to the question pool later still gets a (generic) icon. */
export const iconFor = (category) => CATEGORY_ICONS[category] ?? '❔'

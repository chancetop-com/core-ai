const DIGITS = '零一二三四五六七八九';
const UNITS = ['', '十', '百', '千'];

/** 1 to 9999; a run of empty places in the middle is read as a single 零. */
function belowTenThousand(value: number): string {
  let text = '';
  let skipped = false;
  for (let place = 3; place >= 0; place -= 1) {
    const digit = Math.floor(value / 10 ** place) % 10;
    if (digit === 0) {
      skipped = text !== '';
      continue;
    }
    text += (skipped ? '零' : '') + DIGITS[digit] + UNITS[place];
    skipped = false;
  }
  return text;
}

/** 1021 reads 一千零二十一. Good for whole numbers below a hundred million. */
export function chineseNumber(value: number): string {
  if (value === 0) return DIGITS[0];
  const high = Math.floor(value / 10_000);
  const low = value % 10_000;
  const text = (high > 0 ? `${belowTenThousand(high)}万` : '')
    + (high > 0 && low > 0 && low < 1000 ? '零' : '')
    + belowTenThousand(low);
  return text.replace(/^一十/, '十');
}

/** The way things are counted: 两天, 两千条, but 二十天 and 十二天. */
export function chineseCount(value: number): string {
  if (value === 2) return '两';
  return chineseNumber(value).replace(/^二(?=[千万])/, '两');
}

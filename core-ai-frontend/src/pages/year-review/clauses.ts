const DIGITS = '〇一二三四五六七八九';

/** In a column a year stands upright only when it is written out: 愿 2027 年 becomes 愿二〇二七年. */
function writeYears(text: string): string {
  return text.replace(/ ?(\d{4}) ?/g, (_, year: string) => [...year].map(digit => DIGITS[Number(digit)]).join(''));
}

/** Chinese is set in columns that break where the voice does. */
export function clausesOf(text: string): string[] {
  return writeYears(text).match(/[^，。；！？]+[，。；！？]?/g) ?? [text];
}

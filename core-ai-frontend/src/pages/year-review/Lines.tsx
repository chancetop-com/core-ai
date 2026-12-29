import { clausesOf } from './clauses';

/** One column for every clause. The stop at the end of a column is left to the white space, as it is on a scroll. */
export default function Lines({ text }: { text: string }) {
  return clausesOf(text).map((clause, index) => {
    const [, words, stop] = /^(.*?)([，。；]?)$/.exec(clause) ?? ['', clause, ''];
    return <span key={index}>{words}<i>{stop}</i></span>;
  });
}

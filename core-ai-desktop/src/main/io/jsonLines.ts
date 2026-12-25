// Reads the complete lines of an append-only file from a remembered offset, in constant memory.
import { open } from 'node:fs/promises';

const CHUNK_BYTES = 1024 * 1024;
const NEWLINE = 0x0a;

/**
 * Calls back with each line's raw bytes, valid only during the call, and returns the offset just past
 * the last complete one: a half-written tail is left for the next read.
 */
export async function readLines(file: string, from: number, onLine: (line: Buffer) => void): Promise<number> {
  const handle = await open(file, 'r');
  try {
    const buffer = Buffer.allocUnsafe(CHUNK_BYTES);
    let position = from;
    let offset = from;
    let carry: Buffer[] = [];
    for (;;) {
      const { bytesRead } = await handle.read(buffer, 0, CHUNK_BYTES, position);
      if (bytesRead === 0) return offset;
      const chunk = buffer.subarray(0, bytesRead);
      let lineStart = 0;
      for (let end = chunk.indexOf(NEWLINE); end >= 0; end = chunk.indexOf(NEWLINE, lineStart)) {
        const rest = chunk.subarray(lineStart, end);
        onLine(carry.length ? Buffer.concat([...carry, rest]) : rest);
        carry = [];
        lineStart = end + 1;
        offset = position + lineStart;
      }
      // The read buffer is reused, so an unfinished line has to be copied out of it.
      if (lineStart < bytesRead) carry.push(Buffer.from(chunk.subarray(lineStart)));
      position += bytesRead;
    }
  } finally {
    await handle.close();
  }
}

// Browser sign-in callback: the server's authorize page sends the API key back to a loopback listener.
// The callback path carries a one-time secret, so another page or local process that finds the port can
// neither inject its own key nor abort the sign-in. The secret has to be in the path: the authorize page
// appends "?api_key=" to the callback as it is.
import { randomBytes } from 'node:crypto';
import http from 'node:http';

const LOGIN_TIMEOUT_MS = 120_000;
const PAGE_HEADERS = {
  'Content-Type': 'text/html; charset=utf-8',
  'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'",
};

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function authPage(title: string, message: string, ok: boolean): string {
  const color = ok ? '#4ade80' : '#f87171';
  const mark = ok ? '&#10003;' : '&#10007;';
  return '<!DOCTYPE html><html><head><meta charset="utf-8"><title>' + escapeHtml(title) + '</title><style>body{font-family:-apple-system,sans-serif;display:flex;justify-content:center;align-items:center;height:100vh;margin:0;background:#1a1a2e;color:#e0e0e0}.box{text-align:center;padding:48px}h1{color:' + color + ';margin-bottom:8px}p{color:#888}</style></head><body><div class="box"><h1>' + mark + ' ' + escapeHtml(title) + '</h1><p>' + escapeHtml(message) + '</p></div></body></html>';
}

/** The query of a request to the callback path, or null for any other request. */
function callbackParams(requestUrl: string | undefined, callbackPath: string): URLSearchParams | null {
  const [path, query] = (requestUrl ?? '').split('?', 2);
  return path === callbackPath ? new URLSearchParams(query ?? '') : null;
}

/** Opens the server's sign-in page and resolves with the API key the user authorized. */
export function waitForBrowserCallback(
  serverUrl: string,
  openExternal: (url: string) => void,
  timeoutMs: number = LOGIN_TIMEOUT_MS,
): Promise<string> {
  const callbackPath = `/callback/${randomBytes(32).toString('base64url')}`;
  return new Promise((resolve, reject) => {
    let settled = false;
    const finish = () => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      server.close();
    };
    const server = http.createServer((request, response) => {
      const params = callbackParams(request.url, callbackPath);
      if (!params) {
        response.writeHead(404).end();
        return;
      }
      const apiKey = params.get('api_key')?.trim();
      const error = params.get('error');
      if (error) {
        response.writeHead(200, PAGE_HEADERS);
        response.end(authPage('Login Failed', error, false));
        finish();
        reject(new Error(error));
      } else if (apiKey) {
        response.writeHead(200, PAGE_HEADERS);
        response.end(authPage('Login Complete', 'You may close this tab and return to the app.', true));
        finish();
        resolve(apiKey);
      } else {
        response.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8' });
        response.end('missing api_key');
      }
    });
    const timer = setTimeout(() => {
      finish();
      reject(new Error('timed out waiting for browser confirmation'));
    }, timeoutMs);
    server.on('error', (error) => {
      finish();
      reject(error);
    });
    server.listen(0, '127.0.0.1', () => {
      const address = server.address();
      const port = typeof address === 'object' && address ? address.port : 0;
      openExternal(`${serverUrl}/login?callback=${encodeURIComponent(`http://127.0.0.1:${port}${callbackPath}`)}`);
    });
  });
}

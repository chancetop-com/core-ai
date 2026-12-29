import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import './index.css';
import App from './App';
import { followNewYearTheme } from './components/new-year/useNewYearTheme';

followNewYearTheme();

// All scripts of the page are there, see index.html
try {
  sessionStorage.removeItem('reloads-for-scripts');
} catch {
  // a browser that stores nothing has not counted anything either
}

// When server redeploys, old chunk hashes become 404.
// Vite fires preloadError for dynamic import failures — auto-reload to get new chunks.
window.addEventListener('vite:preloadError', (event) => {
  console.warn('Chunk load failed (likely server redeployed), reloading...', event);
  window.location.reload();
});

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);

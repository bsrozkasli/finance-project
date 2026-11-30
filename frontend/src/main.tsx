import {StrictMode} from 'react';
import {createRoot} from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import App from './App.tsx';
import ErrorBoundary from './components/ui/ErrorBoundary';
import { ToastProvider } from './components/ui/ToastProvider';
// Self-hosted UI font: the E2E boundary guard forbids every non-Spring origin, so no Google Fonts.
// The combined weight files carry a unicode-range per subset, so Turkish glyphs (İ ı Ş ş Ğ ğ) come from `latin-ext`.
import '@fontsource/plus-jakarta-sans/400.css';
import '@fontsource/plus-jakarta-sans/500.css';
import '@fontsource/plus-jakarta-sans/600.css';
import '@fontsource/plus-jakarta-sans/700.css';
import '@fontsource/plus-jakarta-sans/800.css';
import './index.css';

const routerBasename = import.meta.env.BASE_URL.replace(/\/+$/, '');
const showDemoBanner = import.meta.env.VITE_DEMO_BANNER === 'true';

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ErrorBoundary>
      <ToastProvider>
        <BrowserRouter basename={routerBasename}>
          {showDemoBanner && (
            <div role="note" style={{ background: '#352b1d', color: '#e5b66b', padding: '8px 16px', fontSize: 13, textAlign: 'center' }}>
              Demo: bu yayına backend bağlı değil. Veri gerektiren paneller “Veri alınamadı” gösterir; hiçbir rakam örnek veya uydurma değildir.
            </div>
          )}
          <App />
        </BrowserRouter>
      </ToastProvider>
    </ErrorBoundary>
  </StrictMode>,
);

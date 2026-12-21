
import React from 'react';
import ReactDOM from 'react-dom/client';
import App from './App';
import { isNativeMobileApp } from './mobile';

// Inside the Android app: native-feel tweaks in index.html (no tap flash, no text selection outside inputs).
if (isNativeMobileApp()) {
  document.documentElement.classList.add('native-app');
}

const rootElement = document.getElementById('root');
if (!rootElement) {
  throw new Error("Could not find root element to mount to");
}

const root = ReactDOM.createRoot(rootElement);
root.render(
  <React.StrictMode>
    <App />
  </React.StrictMode>
);

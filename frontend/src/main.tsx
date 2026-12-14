import { useLayoutEffect } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Route, Routes, useLocation, useNavigationType } from 'react-router-dom'
import 'maplibre-gl/dist/maplibre-gl.css'
import './globals.css'
import BookingApp from './routes/BookingApp'
import PaymentReturn from './routes/PaymentReturn'
import { AuthModal } from '@/components/auth/AuthModal'
import { AuthProvider } from '@/lib/auth-context'

const paymentPath = '/payment/:result'

function App() {
  const { pathname } = useLocation()
  const navigationType = useNavigationType()
  useLayoutEffect(() => {
    if (navigationType !== 'POP') window.scrollTo(0, 0)
  }, [pathname, navigationType])

  return (
    <AuthProvider>
      <Routes>
        <Route path="/" element={<BookingApp />} />
        <Route path={paymentPath} caseSensitive element={<PaymentReturn />} />
      </Routes>
      <AuthModal />
    </AuthProvider>
  )
}

createRoot(document.getElementById('root')!).render(
  <BrowserRouter>
    <App />
  </BrowserRouter>,
)

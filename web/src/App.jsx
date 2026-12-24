import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom'
import AdminPage from './pages/admin/AdminPage.jsx'
import DevicePage from './pages/device/DevicePage.jsx'
import HomePage from './pages/HomePage.jsx'
import LoginPage from './pages/LoginPage.jsx'
import RequireUser from './RequireUser.jsx'

/**
 * The routes of the website. All pages but the login need a signed-in user, and `/admin` needs an admin.
 * Unknown addresses go to the home page.
 */
export default function App() {
  return (
    <BrowserRouter>
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route element={<RequireUser />}>
          <Route path="/home" element={<HomePage />} />
          <Route path="/device/:deviceId" element={<DevicePage />} />
        </Route>
        <Route element={<RequireUser role="admin" />}>
          <Route path="/admin" element={<AdminPage />} />
        </Route>
        <Route path="*" element={<Navigate to="/home" replace />} />
      </Routes>
    </BrowserRouter>
  )
}

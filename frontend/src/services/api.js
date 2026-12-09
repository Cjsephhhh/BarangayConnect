const API_URL = import.meta.env.VITE_API_URL || 'http://localhost:8080/api/v1'
export async function api(path, options = {}) {
  const token = localStorage.getItem('bc_token')
  const headers = {
    'Content-Type': 'application/json',
    ...(token ? { Authorization: 'Bearer ' + token } : {}),
    ...options.headers,
  }
  let response
  try {
    response = await fetch(API_URL + path, { ...options, headers })
  } catch {
    throw new Error('Cannot reach BarangayConnect. Check your connection and try again.')
  }
  if (response.status === 401 && token && !['/auth/login', '/auth/register'].includes(path)) {
    localStorage.removeItem('bc_token')
    window.location.replace('/login')
    throw new Error('Your session has expired. Please sign in again.')
  }
  const body = response.status === 204 ? null : await response.json().catch(() => ({}))
  if (!response.ok)
    throw new Error(
      body.message || body.detail || body.error || 'Request failed (' + response.status + ')',
    )
  return body
}

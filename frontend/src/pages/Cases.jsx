import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { useAuth } from '../context/AuthContext'
import { api } from '../services/api'
import { ArrowLeft, FileText, Landmark, LogOut, Plus, Search } from 'lucide-react'

const statuses = [
  'SUBMITTED',
  'UNDER_REVIEW',
  'RETURNED',
  'ACCEPTED',
  'FOR_MEDIATION',
  'FOR_CONCILIATION',
  'SETTLED',
  'UNSETTLED',
  'WITHDRAWN',
  'REFERRED',
]
const categories = [
  'Neighborhood dispute',
  'Property or boundary',
  'Debt or payment',
  'Family or interpersonal',
  'Noise or nuisance',
  'Other',
]
const label = (value) => value?.replaceAll('_', ' ') || '—'
const when = (value) =>
  value ? new Date(value).toLocaleString('en-PH', { timeZone: 'Asia/Manila' }) : '—'
const today = () =>
  new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Manila',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(new Date())
const terminal = (status) => ['SETTLED', 'UNSETTLED', 'WITHDRAWN', 'REFERRED'].includes(status)
const json = (method, body) => ({ method, body: JSON.stringify(body) })
const values = (event) => Object.fromEntries(new FormData(event.currentTarget))

function Field({ name, title, value, type = 'text', maxLength, required = true, ...props }) {
  return (
    <label>
      {title}
      <input
        name={name}
        type={type}
        defaultValue={value || ''}
        maxLength={maxLength}
        required={required}
        {...props}
      />
    </label>
  )
}

function IntakeForm({ initial, residents, secretary, onSubmit, busy }) {
  return (
    <form className="case-form" onSubmit={onSubmit}>
      <div className="form-grid">
        {secretary && !initial && (
          <label className="full">
            Registered complainant
            <select name="residentId" required>
              <option value="">Select resident</option>
              {residents.map((r) => (
                <option key={r.id} value={r.id}>
                  {r.full_name}
                </option>
              ))}
            </select>
          </label>
        )}
        <Field
          name="respondentName"
          title="Respondent full name"
          value={initial?.respondent_name}
          maxLength={120}
        />
        <Field
          name="respondentMobile"
          title="Respondent mobile number"
          value={initial?.respondent_mobile}
          pattern="09[0-9]{9}"
          maxLength={11}
        />
        <Field
          name="respondentAddress"
          title="Respondent address"
          value={initial?.respondent_address}
          maxLength={220}
        />
        <Field
          name="relationship"
          title="Relationship of the parties"
          value={initial?.relationship}
          maxLength={120}
        />
        <label>
          Dispute category
          <select name="category" defaultValue={initial?.category || ''} required>
            <option value="">Select category</option>
            {categories.map((c) => (
              <option key={c}>{c}</option>
            ))}
          </select>
        </label>
        <label>
          Preferred language
          <select name="language" defaultValue={initial?.language || 'English'}>
            <option>English</option>
            <option>Filipino</option>
            <option>Cebuano</option>
          </select>
        </label>
        <Field
          name="incidentDate"
          title="Incident date"
          type="date"
          value={initial?.incident_date}
          max={today()}
        />
        <Field
          name="incidentPlace"
          title="Incident location"
          value={initial?.incident_place}
          maxLength={220}
        />
        <label className="full">
          Describe what happened
          <textarea
            name="narrative"
            required
            maxLength={8000}
            rows={5}
            defaultValue={initial?.narrative || ''}
          />
        </label>
        <label className="full">
          Requested resolution
          <textarea
            name="relief"
            required
            maxLength={4000}
            rows={3}
            defaultValue={initial?.relief || ''}
          />
        </label>
      </div>
      <p className="case-muted">
        Your registered name, address and mobile number will be used as complainant details. Verify
        your profile before submitting.
      </p>
      <button className="small-primary" disabled={busy}>
        {initial ? 'Submit corrections' : 'Submit complaint'}
      </button>
    </form>
  )
}

function HearingFields({ officials, hearing }) {
  return (
    <div className="form-grid">
      <label>
        Hearing type
        <select name="type" defaultValue={hearing?.hearing_type || 'MEDIATION'}>
          <option value="MEDIATION">Mediation</option>
          <option value="CONCILIATION">Conciliation</option>
        </select>
      </label>
      <label>
        Presiding official
        <select name="officialId" defaultValue={hearing?.official_id || ''} required>
          <option value="">Select official</option>
          {officials.map((o) => (
            <option key={o.id} value={o.id}>
              {o.full_name} · {label(o.role)}
            </option>
          ))}
        </select>
      </label>
      <Field name="startsAt" title="Start (Philippine time)" type="datetime-local" />
      <Field name="endsAt" title="End (Philippine time)" type="datetime-local" />
      <Field name="venue" title="Venue" value={hearing?.venue} maxLength={160} />
    </div>
  )
}

function hearingPayload(data) {
  return {
    type: data.type,
    officialId: Number(data.officialId),
    startsAt: new Date(data.startsAt + ':00+08:00').toISOString(),
    endsAt: new Date(data.endsAt + ':00+08:00').toISOString(),
    venue: data.venue,
  }
}

export default function Cases() {
  const { user, logout } = useAuth()
  const resident = user?.role === 'RESIDENT'
  const secretary = user?.role === 'BARANGAY_SECRETARY'
  const staff = secretary || user?.role === 'PUNONG_BARANGAY'
  const lupon = user?.role === 'LUPON_MEMBER'
  const [cases, setCases] = useState([])
  const [casePage, setCasePage] = useState(0)
  const [hasNext, setHasNext] = useState(false)
  const [residents, setResidents] = useState([])
  const [officials, setOfficials] = useState([])
  const [selected, setSelected] = useState(null)
  const [mode, setMode] = useState('list')
  const [guidance, setGuidance] = useState(null)
  const [filters, setFilters] = useState({ search: '', status: '', category: '', from: '', to: '' })
  const [error, setError] = useState('')
  const [message, setMessage] = useState('')
  const [busy, setBusy] = useState(false)
  const [loading, setLoading] = useState(true)

  async function load(query = filters, page = 0) {
    const params = new URLSearchParams(Object.entries(query).filter(([, v]) => v))
    params.set('page', String(page))
    params.set('size', '25')
    const result = await api('/cases?' + params.toString())
    setCases(result.items)
    setCasePage(result.page)
    setHasNext(result.hasNext)
  }

  useEffect(() => {
    if (!resident && !staff && !lupon) {
      setLoading(false)
      return
    }
    Promise.all([
      load(),
      ...(secretary ? [api('/cases/residents').then(setResidents)] : []),
      ...(staff ? [api('/cases/officials').then(setOfficials)] : []),
    ])
      .catch((e) => setError(e.message))
      .finally(() => setLoading(false))
  }, [user?.role])

  async function run(action, success) {
    setError('')
    setMessage('')
    setBusy(true)
    try {
      await action()
      if (success) setMessage(success)
    } catch (e) {
      setError(e.message)
    } finally {
      setBusy(false)
    }
  }

  async function open(id) {
    await run(async () => {
      setSelected(await api('/cases/' + id))
      setMode('detail')
    })
  }

  async function mutate(path, method, data, success) {
    await run(async () => {
      setSelected(await api('/cases/' + selected.id + path, json(method, data)))
      setMode('detail')
      await load()
    }, success)
  }

  function submitIntake(event) {
    event.preventDefault()
    const data = values(event)
    if (data.residentId) data.residentId = Number(data.residentId)
    if (mode === 'correct')
      return mutate('/correction', 'PUT', data, 'Complaint corrections submitted.')
    return run(async () => {
      setSelected(await api('/cases', json('POST', data)))
      setMode('detail')
      await load()
    }, 'Complaint filed successfully. You may now attach supporting evidence.')
  }

  async function upload(event) {
    event.preventDefault()
    const form = event.currentTarget
    const data = new FormData(form)
    await run(async () => {
      const response = await fetch(
        (import.meta.env.VITE_API_URL || 'http://localhost:8080/api/v1') +
          '/cases/' +
          selected.id +
          '/evidence',
        {
          method: 'POST',
          headers: { Authorization: 'Bearer ' + localStorage.getItem('bc_token') },
          body: data,
        },
      )
      if (response.status === 401) {
        localStorage.removeItem('bc_token')
        window.location.replace('/login')
        throw new Error('Session expired. Please sign in again.')
      }
      const result = await response.json().catch(() => ({}))
      if (!response.ok) throw new Error(result.message || 'Upload rejected. Maximum 5 MB per file.')
      setSelected(result)
      form.reset()
    }, 'Evidence attached.')
  }

  async function download(file) {
    await run(async () => {
      const response = await fetch(
        (import.meta.env.VITE_API_URL || 'http://localhost:8080/api/v1') +
          '/cases/' +
          selected.id +
          '/evidence/' +
          file.id,
        { headers: { Authorization: 'Bearer ' + localStorage.getItem('bc_token') } },
      )
      if (response.status === 401) {
        localStorage.removeItem('bc_token')
        window.location.replace('/login')
        throw new Error('Session expired. Please sign in again.')
      }
      if (!response.ok) throw new Error('Evidence could not be downloaded.')
      const url = URL.createObjectURL(await response.blob())
      const link = document.createElement('a')
      link.href = url
      link.download = file.filename
      link.click()
      setTimeout(() => URL.revokeObjectURL(url), 1000)
    })
  }

  const updateFilter = (event) =>
    setFilters((previous) => ({ ...previous, [event.target.name]: event.target.value }))
  const selectedStatus = selected?.status
  const editableEvidence =
    (resident || secretary) &&
    ['SUBMITTED', 'UNDER_REVIEW', 'RETURNED', 'ACCEPTED'].includes(selectedStatus)
  const reviewable = secretary && ['SUBMITTED', 'UNDER_REVIEW'].includes(selectedStatus)
  const schedulable =
    staff && ['ACCEPTED', 'FOR_MEDIATION', 'FOR_CONCILIATION'].includes(selectedStatus)
  return (
    <div className="app-shell">
      <aside className="sidebar">
        <div className="brand-lockup">
          <div className="brand-mark">
            <Landmark size={22} />
          </div>
          <span>
            Barangay<span className="brand-light">Connect</span>
          </span>
        </div>
        <Link to="/dashboard" className="side-link">
          <ArrowLeft size={18} /> Dashboard
        </Link>
        <Link to="/cases" className="side-link active" onClick={() => setMode('list')}>
          <FileText size={18} /> Case workspace
        </Link>
        <Link to="/profile" className="side-link">
          My profile
        </Link>
        <div className="side-bottom">
          <button onClick={logout} className="logout-btn">
            <LogOut size={17} /> Sign out
          </button>
        </div>
      </aside>
      <main className="main-area case-area">
        <header className="dash-top">
          <div>
            <span className="crumb">Workspace / Dispute resolution</span>
            <h2>{resident ? 'My complaints' : 'Case management'}</h2>
          </div>
          <Link className="text-action" to="/dashboard">
            Dashboard
          </Link>
        </header>
        <section className="welcome-card">
          <div>
            <p className="eyebrow">KATARUNGANG PAMBARANGAY</p>
            <h1>
              {resident ? 'Resolve concerns with guidance.' : 'Manage cases with confidence.'}
            </h1>
            <p>
              {resident
                ? 'File a complaint, submit evidence and follow your case.'
                : 'Review records, coordinate hearings and document outcomes.'}
            </p>
          </div>
          <FileText size={50} />
        </section>
        {error && (
          <div className="alert" role="alert">
            {error}
          </div>
        )}
        {message && (
          <div className="success-msg" role="status">
            {message}
          </div>
        )}
        {loading ? (
          <p>Loading cases…</p>
        ) : !resident && !staff && !lupon ? (
          <p>This workspace is reserved for residents and handling officials.</p>
        ) : (
          <>
            <nav className="case-toolbar">
              <button
                className="case-secondary"
                onClick={() => {
                  setMode('list')
                  setSelected(null)
                  setError('')
                  setMessage('')
                }}
              >
                Case register
              </button>
              {(resident || secretary) && (
                <>
                  <button
                    className="case-secondary"
                    onClick={() => {
                      setMode('guide')
                      setGuidance(null)
                    }}
                  >
                    Guided assistance
                  </button>
                  <button
                    className="small-primary"
                    onClick={() => {
                      setMode('new')
                      setSelected(null)
                    }}
                  >
                    <Plus size={16} /> {secretary ? 'Encode walk-in' : 'New complaint'}
                  </button>
                </>
              )}
            </nav>
            {mode === 'list' && (
              <section className="settings-panel">
                <h3>Case register</h3>
                <form
                  className="case-form"
                  onSubmit={(e) => {
                    e.preventDefault()
                    run(() => load())
                  }}
                >
                  <div className="form-grid">
                    <label>
                      Search case number or party
                      <input name="search" value={filters.search} onChange={updateFilter} />
                    </label>
                    <label>
                      Status
                      <select name="status" value={filters.status} onChange={updateFilter}>
                        <option value="">All statuses</option>
                        {statuses.map((s) => (
                          <option key={s} value={s}>
                            {label(s)}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label>
                      Category
                      <select name="category" value={filters.category} onChange={updateFilter}>
                        <option value="">All categories</option>
                        {categories.map((c) => (
                          <option key={c}>{c}</option>
                        ))}
                      </select>
                    </label>
                    <label>
                      From date
                      <input type="date" name="from" value={filters.from} onChange={updateFilter} />
                    </label>
                    <label>
                      To date
                      <input type="date" name="to" value={filters.to} onChange={updateFilter} />
                    </label>
                  </div>
                  <button className="small-primary" disabled={busy}>
                    <Search size={16} /> Filter cases
                  </button>
                </form>
                <div className="table-wrap">
                  <table>
                    <thead>
                      <tr>
                        <th>Case number</th>
                        <th>Parties</th>
                        <th>Category</th>
                        <th>Status</th>
                        <th>Filed</th>
                        <th>Action</th>
                      </tr>
                    </thead>
                    <tbody>
                      {cases.map((c) => (
                        <tr key={c.id}>
                          <td>{c.case_number}</td>
                          <td>
                            {c.complainant_name} / {c.respondent_name}
                          </td>
                          <td>{c.category}</td>
                          <td>
                            <span className="status-pill">{label(c.status)}</span>
                          </td>
                          <td>{when(c.created_at)}</td>
                          <td>
                            <button
                              className="table-action"
                              disabled={busy}
                              onClick={() => open(c.id)}
                            >
                              View case
                            </button>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                {cases.length === 0 && <p className="case-muted">No matching complaints.</p>}
                <div className="case-toolbar">
                  <button className="case-secondary" disabled={busy || casePage === 0} onClick={() => run(() => load(filters, casePage - 1))}>Previous</button>
                  <span>Page {casePage + 1}</span>
                  <button className="case-secondary" disabled={busy || !hasNext} onClick={() => run(() => load(filters, casePage + 1))}>Next</button>
                </div>
              </section>
            )}
            {mode === 'guide' && (
              <section className="settings-panel">
                <h3>Guided eligibility checklist</h3>
                <p className="case-muted">
                  Answer these preliminary questions. An official must verify the actual
                  jurisdiction and eligibility.
                </p>
                <form
                  className="case-form"
                  onSubmit={(e) => {
                    e.preventDefault()
                    const data = values(e)
                    run(async () =>
                      setGuidance(
                        await api(
                          '/cases/guidance',
                          json(
                            'POST',
                            Object.fromEntries(
                              Object.entries(data).map(([k, v]) => [k, v === 'yes']),
                            ),
                          ),
                        ),
                      ),
                    )
                  }}
                >
                  {[
                    ['sameCity', 'Do both parties live in the same city or municipality?'],
                    ['urgent', 'Is there an immediate safety risk or urgent need for protection?'],
                    [
                      'publicOfficial',
                      'Does the dispute involve an official acting in an official capacity?',
                    ],
                    ['seriousOffense', 'Could the complaint involve a serious criminal offense?'],
                  ].map(([key, question]) => (
                    <label key={key}>
                      {question}
                      <select name={key} required>
                        <option value="">Select answer</option>
                        <option value="yes">Yes</option>
                        <option value="no">No</option>
                      </select>
                    </label>
                  ))}
                  <button className="small-primary" disabled={busy}>
                    Get guidance
                  </button>
                </form>
                {guidance && (
                  <div className="case-guidance">
                    <h3>{guidance.result}</h3>
                    <p>{guidance.notice}</p>
                    <h4>Typical steps</h4>
                    <ol>
                      {guidance.steps.map((s) => (
                        <li key={s}>{s}</li>
                      ))}
                    </ol>
                    <h4>Prepare these documents</h4>
                    <ul>
                      {guidance.documents.map((d) => (
                        <li key={d}>{d}</li>
                      ))}
                    </ul>
                    <button className="small-primary" onClick={() => setMode('new')}>
                      Continue to complaint
                    </button>
                  </div>
                )}
              </section>
            )}
            {(mode === 'new' || mode === 'correct') && (
              <section className="settings-panel">
                <h3>{mode === 'correct' ? 'Correct returned complaint' : 'Complaint intake'}</h3>
                <IntakeForm
                  key={mode + (selected?.id || '')}
                  initial={mode === 'correct' ? selected : null}
                  secretary={secretary}
                  residents={residents}
                  busy={busy}
                  onSubmit={submitIntake}
                />
              </section>
            )}
            {mode === 'detail' && selected && (
              <>
                <section className="settings-panel">
                  <div className="case-heading">
                    <div>
                      <p className="eyebrow">CASE RECORD</p>
                      <h2>{selected.case_number}</h2>
                    </div>
                    <span className="status-pill">{label(selected.status)}</span>
                  </div>
                  <dl className="case-details">
                    {[
                      ['Complainant', selected.complainant_name],
                      ['Complainant address', selected.complainant_address],
                      ['Respondent', selected.respondent_name],
                      ['Respondent address', selected.respondent_address],
                      ['Category', selected.category],
                      ['Relationship', selected.relationship],
                      ['Incident date', selected.incident_date],
                      ['Location', selected.incident_place],
                      ['Language', selected.language],
                      [
                        'Responsible barangay',
                        selected.responsible_barangay || 'Pending official verification',
                      ],
                    ].map(([k, v]) => (
                      <div key={k}>
                        <dt>{k}</dt>
                        <dd>{v}</dd>
                      </div>
                    ))}
                  </dl>
                  <h4>Incident narrative</h4>
                  <p className="case-description">{selected.narrative}</p>
                  <h4>Requested resolution</h4>
                  <p className="case-description">{selected.relief}</p>
                  {resident && selectedStatus === 'RETURNED' && (
                    <button className="small-primary" onClick={() => setMode('correct')}>
                      Correct complaint
                    </button>
                  )}
                  {resident &&
                    ['SUBMITTED', 'UNDER_REVIEW', 'RETURNED', 'ACCEPTED'].includes(
                      selectedStatus,
                    ) && (
                      <form
                        className="case-form"
                        onSubmit={(e) => {
                          e.preventDefault()
                          const d = values(e)
                          if (window.confirm('Withdraw this complaint?'))
                            mutate('/withdraw', 'PATCH', d, 'Complaint withdrawn.')
                        }}
                      >
                        <Field name="reason" title="Withdrawal reason" maxLength={2000} />
                        <button className="case-secondary" disabled={busy}>
                          Withdraw complaint
                        </button>
                      </form>
                    )}
                </section>
                {reviewable && (
                  <section className="settings-panel">
                    <h3>Secretary review & jurisdiction</h3>
                    <p className="case-muted">
                      Verify the parties’ actual addresses and the responsible barangay before
                      accepting. Automatic geocoding is not configured.
                    </p>
                    <form
                      className="case-form"
                      onSubmit={(e) => {
                        e.preventDefault()
                        mutate('/review', 'PATCH', values(e), 'Review recorded.')
                      }}
                    >
                      <label>
                        Decision
                        <select name="decision">
                          <option value="UNDER_REVIEW">Under review</option>
                          <option value="ACCEPTED">Accept complaint</option>
                          <option value="RETURNED">Return for correction</option>
                          <option value="REFERRED">Refer to another office</option>
                        </select>
                      </label>
                      <Field
                        name="barangay"
                        title="Verified responsible barangay (required for acceptance)"
                        required={false}
                        maxLength={160}
                      />
                      <label>
                        Remarks / referral reason
                        <textarea name="remarks" required maxLength={2000} rows={3} />
                      </label>
                      <button className="small-primary" disabled={busy}>
                        Save review
                      </button>
                    </form>
                  </section>
                )}
                <section className="settings-panel">
                  <h3>Supporting evidence</h3>
                  <p className="case-muted">
                    Up to five JPG, PNG or PDF files, 5 MB each. Downloads require case access.
                  </p>
                  {selected.evidence.map((file) => (
                    <div className="case-event" key={file.id}>
                      <span>{file.filename}</span>
                      <button
                        className="table-action"
                        disabled={busy}
                        onClick={() => download(file)}
                      >
                        Download
                      </button>
                    </div>
                  ))}
                  {editableEvidence && selected.evidence.length < 5 && (
                    <form className="case-form" onSubmit={upload}>
                      <label>
                        Select evidence
                        <input name="file" type="file" accept=".jpg,.jpeg,.png,.pdf" required />
                      </label>
                      <button className="small-primary" disabled={busy}>
                        Upload evidence
                      </button>
                    </form>
                  )}
                </section>
                <section className="settings-panel">
                  <h3>Hearings</h3>
                  {selected.hearings.length === 0 && (
                    <p className="case-muted">No hearing scheduled yet.</p>
                  )}
                  {selected.hearings.map((h) => (
                    <article className="case-hearing" key={h.id}>
                      <div className="case-heading">
                        <h4>{label(h.hearing_type)}</h4>
                        <span className="status-pill">{label(h.status)}</span>
                      </div>
                      <p>
                        {when(h.starts_at)} — {when(h.ends_at)}
                      </p>
                      <p>
                        {h.venue} · {h.official_name}
                      </p>
                      {h.reason && <p>Reason: {h.reason}</p>}
                      {h.status === 'COMPLETED' && (
                        <p>
                          Complainant: {h.complainant_present ? 'Present' : 'Absent'} · Respondent:{' '}
                          {h.respondent_present ? 'Present' : 'Absent'}
                        </p>
                      )}
                      {!terminal(selectedStatus) &&
                        h.status === 'SCHEDULED' &&
                        (staff || (lupon && Number(user.id) === Number(h.official_id))) && (
                          <form
                            className="case-form"
                            onSubmit={(e) => {
                              e.preventDefault()
                              const d = values(e)
                              mutate(
                                '/hearings/' + h.id + '/attendance',
                                'PATCH',
                                {
                                  complainantPresent: d.complainantPresent === 'yes',
                                  respondentPresent: d.respondentPresent === 'yes',
                                },
                                'Attendance recorded.',
                              )
                            }}
                          >
                            <div className="form-grid">
                              {[
                                ['complainantPresent', 'Complainant attendance'],
                                ['respondentPresent', 'Respondent attendance'],
                              ].map(([k, t]) => (
                                <label key={k}>
                                  {t}
                                  <select name={k} required>
                                    <option value="">Select</option>
                                    <option value="yes">Present</option>
                                    <option value="no">Absent</option>
                                  </select>
                                </label>
                              ))}
                            </div>
                            <button className="small-primary" disabled={busy}>
                              Record attendance
                            </button>
                          </form>
                        )}
                      {!terminal(selectedStatus) && h.status === 'SCHEDULED' && staff && (
                        <>
                          <details>
                            <summary>Reschedule hearing</summary>
                            <form
                              className="case-form"
                              onSubmit={(e) => {
                                e.preventDefault()
                                const d = values(e)
                                mutate(
                                  '/hearings/' + h.id + '/reschedule',
                                  'PATCH',
                                  { hearing: hearingPayload(d), reason: d.reason },
                                  'Hearing rescheduled.',
                                )
                              }}
                            >
                              <HearingFields officials={officials} hearing={h} />
                              <Field name="reason" title="Reschedule reason" maxLength={2000} />
                              <button className="small-primary" disabled={busy}>
                                Save schedule
                              </button>
                            </form>
                          </details>
                          <details>
                            <summary>Cancel hearing</summary>
                            <form
                              className="case-form"
                              onSubmit={(e) => {
                                e.preventDefault()
                                mutate(
                                  '/hearings/' + h.id + '/cancel',
                                  'PATCH',
                                  values(e),
                                  'Hearing cancelled.',
                                )
                              }}
                            >
                              <Field name="reason" title="Cancellation reason" maxLength={2000} />
                              <button className="case-secondary" disabled={busy}>
                                Cancel hearing
                              </button>
                            </form>
                          </details>
                        </>
                      )}
                    </article>
                  ))}
                  {schedulable && (
                    <form
                      className="case-form"
                      onSubmit={(e) => {
                        e.preventDefault()
                        mutate(
                          '/hearings',
                          'POST',
                          hearingPayload(values(e)),
                          'Hearing scheduled. Inform both parties manually until SMS is configured.',
                        )
                      }}
                    >
                      <h4>Schedule hearing</h4>
                      <HearingFields officials={officials} />
                      <button className="small-primary" disabled={busy}>
                        Save hearing
                      </button>
                    </form>
                  )}
                </section>
                {staff && ['FOR_MEDIATION', 'FOR_CONCILIATION'].includes(selectedStatus) && (
                  <section className="settings-panel">
                    <h3>Record case outcome</h3>
                    <p className="case-muted">
                      Complete or cancel outstanding hearings first. Unsettled outcomes require
                      completed conciliation.
                    </p>
                    <form
                      className="case-form"
                      onSubmit={(e) => {
                        e.preventDefault()
                        const d = values(e)
                        if (window.confirm('Record this outcome and close the case?'))
                          mutate('/outcome', 'PATCH', d, 'Case outcome recorded.')
                      }}
                    >
                      <div className="form-grid">
                        <label>
                          Outcome
                          <select name="status">
                            <option value="SETTLED">Settled</option>
                            <option value="UNSETTLED">Unsettled</option>
                          </select>
                        </label>
                        <label>
                          Type
                          <select name="type">
                            <option>Amicable settlement</option>
                            <option>Arbitration award</option>
                            <option>No agreement</option>
                          </select>
                        </label>
                        <Field name="date" title="Outcome date" type="date" max={today()} />
                      </div>
                      <label>
                        Terms / outcome details
                        <textarea name="terms" rows={4} maxLength={8000} required />
                      </label>
                      <button className="small-primary" disabled={busy}>
                        Record and close case
                      </button>
                    </form>
                  </section>
                )}
                {selected.outcome_type && (
                  <section className="settings-panel">
                    <h3>Recorded outcome</h3>
                    <p>
                      {selected.outcome_type} · {selected.outcome_date}
                    </p>
                    <p className="case-description">{selected.outcome_terms}</p>
                  </section>
                )}
                <section className="settings-panel">
                  <h3>Case timeline</h3>
                  {selected.timeline.map((event) => (
                    <div className="case-event" key={event.id}>
                      <div>
                        <b>{label(event.event_type)}</b>
                        <p>{event.description}</p>
                      </div>
                      <small>{when(event.created_at)}</small>
                    </div>
                  ))}
                </section>
              </>
            )}
          </>
        )}
        <footer className="dash-footer">BarangayConnect · Guided dispute resolution</footer>
      </main>
    </div>
  )
}

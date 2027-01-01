import { Component, useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { calculatePlan, getCatalog, getWeather, getPrivateTrips, getInvitations, acceptInvitation, rejectInvitation, login, register, googleLogin, resetPasswordWithGoogle, getCurrentUser, updateProfile, savePrivateTrip, deletePrivateTrip, planPrivateTrip, updatePrivateTrip, PlanningError, type Alternative, type AuthUser, type Catalog, type PlanRequest, type PlanResult, type WeatherForecast, type PrivateTrip, type TripInvitation } from './api';
import { Results } from './results';
import { PassengerFields, StyledSelect, modes, type Passenger } from './passengers';
import islandsGeoJson from './islas-generalizadas.json';
import './styles.css';
import { I18nProvider, LanguageSelector, useI18n } from './i18n';
import { statusTranslations, translateServerMessage, weatherTexts } from './messages';
import { parseNights, routeIslands } from './trip';

const initialTrip: PlanRequest = {
  origin: '',
  destination: '',
  startDate: '',
  endDate: '',
  visits: [],
  allowedModes: modes.map((mode) => mode.id),
  preferredMode: null,
  passengerConstraints: [],
};

const islandFeatureById: Record<string, any> = Object.fromEntries(
  (islandsGeoJson as any).features.map((feature: any) => [feature.properties.etiqueta.toUpperCase().replaceAll(' ', '_'), feature]),
);
const lanzaroteFeature = islandFeatureById.LANZAROTE;
if (lanzaroteFeature?.geometry?.coordinates?.length > 3) {
  islandFeatureById.LA_GRACIOSA = { ...lanzaroteFeature, properties: { ...lanzaroteFeature.properties, etiqueta: 'La Graciosa', longitud: -13.505, latitud: 29.405 }, geometry: { type: 'MultiPolygon', coordinates: [lanzaroteFeature.geometry.coordinates[3]] } };
  islandFeatureById.LANZAROTE = { ...lanzaroteFeature, geometry: { ...lanzaroteFeature.geometry, coordinates: lanzaroteFeature.geometry.coordinates.filter((_: any, index: number) => index !== 3) } };
}
const islandBounds = { minLon: -18.25, maxLon: -13.35, minLat: 27.55, maxLat: 29.55 };
const islandCaptionTranslations: Record<string, Record<string, string>> = {
  en: { Tenerife: 'Sea and mountains', 'Gran Canaria': 'Mountains and villages', Lanzarote: 'Volcanic landscape', Fuerteventura: 'Atlantic beaches', 'La Palma': 'Lush nature', 'La Gomera': 'Forests and ravines', 'El Hierro': 'Volcanic coast', 'La Graciosa': 'Calm and sand' },
  ca: { Tenerife: 'Mar i muntanya', 'Gran Canaria': 'Muntanyes i pobles', Lanzarote: 'Paisatge volcànic', Fuerteventura: 'Platges atlàntiques', 'La Palma': 'Natura exuberant', 'La Gomera': 'Boscos i barrancs', 'El Hierro': 'Costa volcànica', 'La Graciosa': 'Calma i sorra' },
  de: { Tenerife: 'Meer und Berge', 'Gran Canaria': 'Berge und Dörfer', Lanzarote: 'Vulkanlandschaft', Fuerteventura: 'Atlantikstrände', 'La Palma': 'Üppige Natur', 'La Gomera': 'Wälder und Schluchten', 'El Hierro': 'Vulkanische Küste', 'La Graciosa': 'Ruhe und Sand' },
  fr: { Tenerife: 'Mer et montagne', 'Gran Canaria': 'Montagnes et villages', Lanzarote: 'Paysage volcanique', Fuerteventura: 'Plages atlantiques', 'La Palma': 'Nature luxuriante', 'La Gomera': 'Forêts et ravins', 'El Hierro': 'Côte volcanique', 'La Graciosa': 'Calme et sable' },
};
function projectIsland([lon, lat]: number[]) {
  return [(lon - islandBounds.minLon) / (islandBounds.maxLon - islandBounds.minLon) * 720,
    (islandBounds.maxLat - lat) / (islandBounds.maxLat - islandBounds.minLat) * 300];
}
function geometryPath(feature: any) {
  return feature.geometry.coordinates.flatMap((polygon: any[]) => polygon).map((ring: any[]) => `${ring.map((point, i) => `${i ? 'L' : 'M'}${projectIsland(point).map((value) => value.toFixed(2)).join(' ')}`).join(' ')} Z`).join(' ');
}
function geometryCenter(feature: any) { return projectIsland([feature.properties.longitud, feature.properties.latitud]); }

function IslandMap({ catalog, visits, onToggle, onNightsChange, disabled = false }: {
  catalog: Catalog; visits: PlanRequest['visits'];
  onToggle: (island: string) => void; onNightsChange: (island: string, nights: number) => void;
  disabled?: boolean;
}) {
  const { t } = useI18n();
  const [editingNights, setEditingNights] = useState<Record<string, string>>({});
  const selected = new Set(visits.map((visit) => visit.island));
  const clearNightText = (island: string) => setEditingNights(({ [island]: _, ...rest }) => rest);
  // El texto a medio escribir no debe sobrevivir a la isla: al volver a marcarla
  // se vería un número distinto del que se calcula.
  const toggleIsland = (island: string) => { clearNightText(island); onToggle(island); };
  const nightValue = (island: string, fallback: number) => editingNights[island] ?? String(fallback);
  const updateNightText = (island: string, value: string) => {
    setEditingNights((current) => ({ ...current, [island]: value }));
    onNightsChange(island, parseNights(value));
  };
  return <div className="island-map-wrap">
    <svg className="island-map" viewBox="0 0 720 330" role="group" aria-label={t('islandMap')}>
      {catalog.islands.map((island) => {
        if (island.id === 'LA_GRACIOSA') return null;
        const feature = islandFeatureById[island.id];
        if (!feature) return null;
        const d = geometryPath(feature);
        const [x, y] = geometryCenter(feature);
        const labelOffset: Record<string, number> = { LA_PALMA: 52, TENERIFE: 72, GRAN_CANARIA: 52, FUERTEVENTURA: 52, LANZAROTE: -18 };
        const labelY = Math.min(320, y + (labelOffset[island.id] ?? 34));
        const isSelected = selected.has(island.id);
        const controlX = island.id === 'LANZAROTE' ? x - 175 : x - 75;
        const controlY = island.id === 'LANZAROTE' ? y - 18 : labelY + 12;
        const labelX = island.id === 'LANZAROTE' ? (isSelected ? controlX + 86 : x - 45) : x;
        const visibleLabelY = island.id === 'LANZAROTE' && isSelected ? controlY - 8 : labelY;
        const blocked = disabled;
        return <g key={island.id} className={`map-island${isSelected ? ' is-selected' : ''}${blocked ? ' is-blocked' : ''}`}
          role="button" tabIndex={blocked ? -1 : 0} aria-label={`${island.name}${isSelected ? `, ${t('islandSelected')}` : ''}${blocked ? `, ${t('islandUnavailable')}` : ''}`}
          aria-disabled={blocked} onClick={() => !blocked && toggleIsland(island.id)}
          onKeyDown={(event) => { if (!blocked && (event.key === 'Enter' || event.key === ' ')) { event.preventDefault(); toggleIsland(island.id); } }}>
          <path className="map-hit" d={d} />
          <text className={`map-island-label map-label-${island.id}`} x={labelX} y={visibleLabelY} textAnchor="middle">{island.name}</text>
          {isSelected && <foreignObject className="map-nights-control" x={controlX} y={controlY} width="150" height="44">
            <div className="map-night-field" onClick={(event) => event.stopPropagation()} onKeyDown={(event) => event.stopPropagation()}>
            <input aria-label={`${t('nightsIn')} ${island.name}`} type="text" inputMode="numeric" pattern="[0-9]*"
              value={nightValue(island.id, visits.find((visit) => visit.island === island.id)?.nights ?? 1)}
              disabled={disabled} onChange={(event) => updateNightText(island.id, event.target.value.replace(/[^\d.,]/g, ''))}
              onBlur={() => clearNightText(island.id)} />
              <span>{t('nightsShort')}</span>
            </div>
          </foreignObject>}
        </g>;
      })}
    </svg>
    <div className="mobile-stay-list" aria-label={t('islandMap')}>
      {catalog.islands.filter((island) => selected.has(island.id)).map((island) => {
        const visit = visits.find((item) => item.island === island.id);
        return <label key={island.id} className="mobile-stay-item">
          <span>{island.name}</span>
          <input aria-label={`${t('nightsIn')} ${island.name}`} type="text" inputMode="numeric" pattern="[0-9]*"
            value={nightValue(island.id, visit?.nights ?? 1)}
            onChange={(event) => updateNightText(island.id, event.target.value.replace(/[^\d.,]/g, ''))}
            onBlur={() => clearNightText(island.id)} disabled={disabled} />
          <span>{t('nightsShort')}</span>
        </label>;
      })}
    </div>
  </div>;
}

function weatherLabel(code: number | null, language: string) {
  const text = weatherTexts[language] ?? weatherTexts.es;
  if (code === null) return text[0];
  if (code === 0) return text[1];
  if (code <= 3) return text[2];
  if (code <= 48) return text[3];
  if (code <= 67 || (code >= 80 && code <= 82)) return text[4];
  if (code <= 77) return text[5];
  if (code >= 95) return text[6];
  return text[7];
}

function WeatherPanel({ forecasts, loading, unavailable }: { forecasts: WeatherForecast[]; loading: boolean; unavailable: boolean }) {
  const { t, language } = useI18n();
  if (loading) return <p className="weather-status" role="status">{t('weatherLoading')}</p>;
  if (!forecasts.length) return unavailable ? <p className="weather-status" role="status">{t('weatherUnavailable')}</p> : null;
  return <div className="weather-panel" aria-label={t('weatherTitle')}>
    <div className="weather-heading"><span>{t('weatherTitle')}</span><small>{t('weatherLive')}</small></div>
    <div className="weather-list">
      {forecasts.map((forecast) => <article className="weather-card" key={`${forecast.island}-${forecast.date}`}>
        <strong>{forecast.islandName}</strong>
        <span className="weather-condition">{weatherLabel(forecast.weatherCode, language)}</span>
        <span className="weather-temperature">{forecast.temperatureMax === null ? '—' : `${Math.round(forecast.temperatureMax)}°`} <small>/ {forecast.temperatureMin === null ? '—' : `${Math.round(forecast.temperatureMin)}°`}</small></span>
        {forecast.precipitationProbability !== null && <span className="weather-meta">{t('weatherRain')} {forecast.precipitationProbability}%</span>}
      </article>)}
    </div>
    <p className="weather-attribution">{t('weatherAttribution')}</p>
  </div>;
}

/** Conserva lo escrito al visitar otra página y volver al planificador. */
const keptForm: {
  draft: PlanRequest; differentEnd: boolean; passengers: Passenger[]; nextPassengerId: number;
  calculatedRequest: PlanRequest | null; result: PlanResult | null;
} = { draft: initialTrip, differentEnd: false, passengers: [], nextPassengerId: 1, calculatedRequest: null, result: null };

function PlanningForm({ catalog, auth, onRequestLogin }: { catalog: Catalog; auth: AuthUser | null; onRequestLogin: () => void }) {
  const { t, language } = useI18n();
  const [draft, setDraft] = useState(keptForm.draft);
  const [differentEnd, setDifferentEnd] = useState(keptForm.differentEnd);
  const [passengers, setPassengers] = useState<Passenger[]>(keptForm.passengers);
  const nextPassengerId = useRef(keptForm.nextPassengerId);
  const [calculatedRequest, setCalculatedRequest] = useState<PlanRequest | null>(keptForm.calculatedRequest);
  const [result, setResult] = useState<PlanResult | null>(keptForm.result);
  const shownResult = useRef(keptForm.result);
  useEffect(() => {
    Object.assign(keptForm, { draft, differentEnd, passengers, nextPassengerId: nextPassengerId.current, calculatedRequest, result });
  }, [draft, differentEnd, passengers, calculatedRequest, result]);
  const [error, setError] = useState<{ message: string; field?: keyof PlanRequest | 'passengers' } | null>(null);
  const [busy, setBusy] = useState(false);
  const [storageMessage, setStorageMessage] = useState('');
  const [saveNotice, setSaveNotice] = useState('');
  const [saveError, setSaveError] = useState('');
  const savingTrip = useRef(false);
  const [weather, setWeather] = useState<WeatherForecast[]>([]);
  const [weatherLoading, setWeatherLoading] = useState(false);
  const [weatherUnavailable, setWeatherUnavailable] = useState(false);
  const minimumDate = new Date().toISOString().slice(0, 10);
  const islandName = (id: string) => catalog.islands.find((island) => island.id === id)?.name ?? id;
  const tripDisplayName = (request: PlanRequest, route: Alternative) => {
    const finalIsland = routeIslands(route, request).at(-1) ?? request.origin;
    return `Viaje ${islandName(request.origin)} → ${islandName(finalIsland)}`;
  };
  const destination = differentEnd ? draft.destination : draft.origin;
  const allowedModes = passengers.length === 0 ? draft.allowedModes :
    modes.map((mode) => mode.id).filter((mode) =>
      passengers.some((passenger) => passenger.allowedModes.includes(mode)));

  const weatherIslands = [...new Set(draft.visits.map((visit) => visit.island))].join(',');
  useEffect(() => {
    const islands = weatherIslands ? weatherIslands.split(',') : [];
    if (!draft.startDate || !islands.length) {
      setWeather([]);
      setWeatherUnavailable(false);
      setWeatherLoading(false);
      return;
    }
    const controller = new AbortController();
    setWeatherLoading(true);
    setWeatherUnavailable(false);
    Promise.all(islands.map((island) => getWeather(island, draft.startDate, controller.signal).catch(() => null)))
      .then((responses) => {
        if (!controller.signal.aborted) {
          const valid = responses.filter((response): response is WeatherForecast => response !== null);
          setWeather(valid);
          setWeatherUnavailable(valid.length === 0);
        }
      })
      .finally(() => { if (!controller.signal.aborted) setWeatherLoading(false); });
    return () => controller.abort();
  }, [draft.startDate, weatherIslands]);

  useEffect(() => {
    if (!result || result === shownResult.current) return;
    shownResult.current = result;
    requestAnimationFrame(() => {
      const heading = document.getElementById('results-title');
      heading?.scrollIntoView({ block: 'start', behavior: 'smooth' });
      heading?.focus();
    });
  }, [result]);

  function invalidateResults() {
    setResult(null);
    setCalculatedRequest(null);
    setError(null);
    setStorageMessage('');
    setSaveError('');
  }

  function update(changes: Partial<PlanRequest>) {
    setDraft({ ...draft, ...changes });
    invalidateResults();
  }

  function updatePassengers(next: Passenger[]) {
    setPassengers(next);
    invalidateResults();
  }

  function toggleVisitIsland(island: string) {
    const existing = draft.visits.findIndex((visit) => visit.island === island);
    if (existing >= 0) update({ visits: draft.visits.filter((_, index) => index !== existing) });
    else if (draft.visits.length < maxVisits) update({ visits: [...draft.visits, { island, nights: 1 }] });
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const startDate = String(form.get('startDate') ?? '');
    const endDate = String(form.get('endDate') ?? '');
    invalidateResults();
    if (startDate < minimumDate) {
      setError({ field: 'startDate', message: t('startDatePast') });
      return;
    }
    if (endDate < minimumDate) {
      setError({ field: 'endDate', message: t('endDatePast') });
      return;
    }
    if (differentEnd && !destination) {
      setError({ field: 'destination', message: t('destinationRequired') });
      return;
    }
    if (!draft.origin) {
      setError({ field: 'origin', message: t('originRequired') });
      return;
    }
    if (passengers.length === 0) {
      setError({ field: 'passengers', message: t('passengersRequired') });
      return;
    }
    if (passengers.some((passenger) => !passenger.name.trim() || !passenger.email.trim() || !passenger.allowedModes.length)) {
      setError({ field: 'passengers', message: t('passengersIncomplete') });
      return;
    }
    if (passengers.length > 0 && allowedModes.length === 0) {
      setError({ field: 'passengers', message: t('groupModeRequired') });
      return;
    }
    const request = { ...draft, startDate, endDate, destination, allowedModes, preferredMode: null,
      // The numeric suffix keeps duplicate names distinct for the planner, but
      // it is an internal identifier and must never become part of the name
      // shown in the itinerary.
      passengerConstraints: passengers.map((passenger) => ({ id: `${passenger.name.trim() || 'Pasajero'}::${passenger.id}`, alias: passenger.name.trim(), email: passenger.email.trim(), allowedModes: passenger.allowedModes, vehicleRequired: passenger.vehicleRequired, maxConnections: passenger.maxConnections, maxArrivalDifferenceMinutes: passenger.maxArrivalDifferenceMinutes, preferredMode: passenger.preferredMode, stayToleranceNights: passenger.stayToleranceNights })) };
    setDraft({ ...draft, startDate, endDate });
    setBusy(true);
    try {
      setResult(await calculatePlan(request));
      setCalculatedRequest(request);
    } catch (failure) {
      setError({
        message: failure instanceof Error ? translateServerMessage(failure.message, language) : t('planningError'),
        field: failure instanceof PlanningError ? failure.field : undefined,
      });
    } finally {
      setBusy(false);
    }
  }

  const maxVisits = catalog.islands.length;
  const tripError = error?.field && ['origin', 'destination', 'startDate', 'endDate'].includes(error.field);
  const visitError = error?.field === 'visits';
  const passengerError = error?.field === 'passengers';
  const errorMessage = error && <p className="form-error" id="planning-error" role="alert">{error.message}</p>;

  function fieldError(field: keyof PlanRequest) {
    return error?.field === field ? { 'aria-invalid': true, 'aria-describedby': 'planning-error' } : {};
  }

  return (
    <>
    <div className="planning-grid" id="planificador">
      <form className="panel trip-form" onSubmit={handleSubmit} aria-labelledby="configuration-title">
        <div className="panel-heading">
          <h2 id="configuration-title">{t('configure')}</h2>
        </div>
        <fieldset disabled={busy} className="form-fields">
          <div className="config-columns">
            <div className="config-left">
          <fieldset className="form-section first-section">
            <legend>{t('routeDates')}</legend>
            <div className="fields route-fields">
              <label className="route-control">
                <span className="field-caption">{t('startIsland')}<span aria-hidden="true">*</span></span>
                <StyledSelect ariaLabel={t('startIsland')} placeholder={t('selectIsland')} value={draft.origin} invalid={error?.field === 'origin'}
                  options={[{ value: '', label: t('selectIsland') }, ...catalog.islands.filter((island) => island.id !== 'LA_GRACIOSA').map((island) => ({ value: island.id, label: island.name, disabled: differentEnd && island.id === draft.destination }))]}
                  onChange={(nextOrigin) => {
                    update({ origin: nextOrigin });
                  }} />
                <span className="origin-toggle">
                  <input type="checkbox" checked={differentEnd} onChange={(event) => {
                    setDifferentEnd(event.target.checked);
                    update({ destination: '' });
                  }} />
                  {t('finishOther')}
                </span>
              </label>
              <label className="route-control end-island">
                <span className="field-caption">{t('endIsland')}</span>
                <StyledSelect ariaLabel={t('endIsland')} placeholder={differentEnd ? t('selectIsland') : t('activateEnd')} value={draft.destination} disabled={!differentEnd} invalid={error?.field === 'destination'}
                  options={[{ value: '', label: differentEnd ? t('selectIsland') : t('activateEnd') }, ...catalog.islands.filter((island) => island.id !== 'LA_GRACIOSA').map((island) => ({ value: island.id, label: island.name, disabled: island.id === draft.origin }))]}
                  onChange={(nextDestination) => {
                    update({ destination: nextDestination });
                  }} />
              </label>
              <div className="fields date-fields">
                <label className="route-control date-control">
                  <span className="field-caption">{t('startDate')}<span aria-hidden="true">*</span></span>
                  <input aria-label={t('startDate')} type="date" name="startDate" required min={minimumDate} max={catalog.validUntil ?? undefined} value={draft.startDate} {...fieldError('startDate')}
                    onChange={(event) => update({ startDate: event.target.value })} />
                </label>
                <label className="route-control date-control">
                  <span className="field-caption">{t('endDate')}<span aria-hidden="true">*</span></span>
                  <input aria-label={t('endDate')} type="date" name="endDate" required min={draft.startDate && draft.startDate > minimumDate ? draft.startDate : minimumDate} max={catalog.validUntil ?? undefined}
                    value={draft.endDate} {...fieldError('endDate')} onChange={(event) => update({ endDate: event.target.value })} />
                </label>
              </div>
            </div>
            {tripError && errorMessage}
          </fieldset>

          <fieldset className="form-section" aria-label={t('stays')} aria-describedby={visitError ? 'planning-error' : undefined}>
            <div className="section-heading">
              <span className="section-title">{t('stays')}</span>
              <span className="section-rule" aria-hidden="true" />
            </div>
            <p className="hint">{t('staysHint')}</p>
            <p className="hint">{t('unavailableGraciosa')}</p>
            <IslandMap catalog={catalog} visits={draft.visits} disabled={busy} onToggle={toggleVisitIsland}
              onNightsChange={(island, nights) => update({ visits: draft.visits.map((visit) => visit.island === island ? { ...visit, nights } : visit) })} />
            <WeatherPanel forecasts={weather} loading={weatherLoading} unavailable={weatherUnavailable} />
            {draft.visits.length > maxVisits && <p className="hint">{t('removeStayHint')}</p>}
            {visitError && errorMessage}
          </fieldset>

            </div>
            <div className="config-right">

          <fieldset className="form-section" aria-label={t('passengers')} aria-describedby={passengerError ? 'planning-error' : undefined}>
            <div className="section-heading">
              <span className="section-title">{t('passengers')}</span>
              <span className="section-rule" aria-hidden="true" />
              <button type="button" className="secondary section-action passenger-add" aria-label={t('addPassenger')} onClick={() => {
                const id = nextPassengerId.current++;
                updatePassengers([...passengers, { id, name: '', email: '', allowedModes: modes.map((mode) => mode.id), vehicleRequired: false, maxConnections: null, maxArrivalDifferenceMinutes: null, preferredMode: null, stayToleranceNights: null }]);
              }}>
                <svg className="person-plus-icon" viewBox="0 0 24 24" aria-hidden="true">
                  <circle cx="9" cy="7" r="3" />
                  <path d="M3.5 18.5c.6-3 2.5-4.5 5.5-4.5s4.9 1.5 5.5 4.5" />
                  <path d="M18 13v7M14.5 16.5h7" />
                </svg>
              </button>
            </div>
            {passengers.map((passenger, index) => (
              <PassengerFields key={passenger.id} passenger={passenger} index={index}
                onChange={(changed) => updatePassengers(passengers.map((item) => item.id === changed.id ? changed : item))}
                onRemove={() => updatePassengers(passengers.filter((item) => item.id !== passenger.id))} />
            ))}
            {passengerError && errorMessage}
          </fieldset>

            </div>
          </div>

          {!tripError && !visitError && !passengerError && errorMessage}
          <button className="primary" type="submit">{busy ? t('calculating') : t('calculate')}</button>
        </fieldset>
      </form>
      {result && <Results result={result} busy={busy} islandName={islandName} draft={calculatedRequest ?? { ...draft, destination, allowedModes, preferredMode: null }} signedIn={Boolean(auth?.token)} onSave={async (route, shared) => {
        if (savingTrip.current) return;
        savingTrip.current = true;
        setSaveError('');
        if (!calculatedRequest) { savingTrip.current = false; return; }
        if (!auth?.token) {
          onRequestLogin();
          savingTrip.current = false;
          return;
        }
        try { await savePrivateTrip(auth.token, calculatedRequest, route, shared, tripDisplayName(calculatedRequest, route)); setSaveNotice(shared ? t('saveShared') : t('savePrivate')); }
        catch (failure) { setSaveError(failure instanceof Error ? translateServerMessage(failure.message, language) : t('saveError')); }
        finally { savingTrip.current = false; }
      }} />}
      {saveNotice && <SaveNotice message={saveNotice} onClose={() => setSaveNotice('')} />}
      {saveError && <p className="storage-message form-error" role="alert">{saveError}</p>}
      {storageMessage && <p className="storage-message" role="status">{storageMessage}</p>}
    </div>
    </>
  );
}

// El aviso recibe el foco: si se quedara en «Guardar», Intro guardaría el viaje otra vez.
function SaveNotice({ message, onClose }: { message: string; onClose: () => void }) {
  const { t } = useI18n();
  const closeRef = useRef<HTMLButtonElement>(null);
  const acceptRef = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    acceptRef.current?.focus();
    return () => previous?.focus();
  }, []);
  const handleKeys = (event: React.KeyboardEvent) => {
    if (event.key === 'Escape') onClose();
    if (event.key === 'Enter' && event.repeat) event.preventDefault();
    if (event.key === 'Tab') {
      event.preventDefault();
      (document.activeElement === acceptRef.current ? closeRef : acceptRef).current?.focus();
    }
  };
  return <dialog className="auth-dialog save-notice" open aria-modal="true" aria-labelledby="save-notice-title" onKeyDown={handleKeys}><section className="auth-panel"><button ref={closeRef} className="dialog-close" type="button" aria-label={t('authClose')} onClick={onClose}>×</button><p className="auth-kicker">{t('savedKicker')}</p><h2 id="save-notice-title">{t('savedTitle')}</h2><p className="auth-description">{message}</p><button ref={acceptRef} className="primary" type="button" onClick={onClose}>{t('acceptNotice')}</button></section></dialog>;
}

function LoginPanel({ onAuthenticated, onClose }: { onAuthenticated: (user: AuthUser) => void; onClose: () => void }) {
  const { t, language } = useI18n();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const googleButtonRef = useRef<HTMLDivElement>(null);
  const [email, setEmail] = useState(''); const [password, setPassword] = useState(''); const [fullName, setFullName] = useState(''); const [phone, setPhone] = useState(''); const [confirmation, setConfirmation] = useState(''); const [mode, setMode] = useState<'login'|'register'|'recover'>('login'); const [message, setMessage] = useState(''); const [success, setSuccess] = useState('');
  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;
    const selector = 'button:not([disabled]), input:not([disabled]), [tabindex]:not([tabindex="-1"])';
    const keepFocusInside = (event: KeyboardEvent) => {
      if (event.key !== 'Tab') return;
      const focusable = Array.from(dialog.querySelectorAll<HTMLElement>(selector));
      if (!focusable.length) return;
      const first = focusable[0]; const last = focusable[focusable.length - 1];
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus(); }
      else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus(); }
    };
    dialog.addEventListener('keydown', keepFocusInside);
    return () => dialog.removeEventListener('keydown', keepFocusInside);
  }, []);
  // Google conserva la primera función que recibe: los datos se leen de aquí.
  const recovery = useRef({ active: false, password: '', confirmation: '' });
  recovery.current = { active: mode === 'recover', password, confirmation };
  async function submit(event: FormEvent) { event.preventDefault(); setMessage(''); setSuccess(''); if (mode === 'recover') { setMessage(password !== confirmation ? t('authPasswordMismatch') : t('authRecoverPending')); return; } if (mode === 'register' && password !== confirmation) { setMessage(t('authPasswordMismatch')); return; } try { if (mode === 'login') { const user = await login(email,password); if(user.token) localStorage.setItem('hora-menos.auth-token', user.token); onAuthenticated(user); } else { const result = await register(email,password,fullName,phone); setMode('login'); setPassword(''); setConfirmation(''); setSuccess(result.message); } } catch (e) { setMessage(e instanceof Error ? translateServerMessage(e.message, language) : t('authLoginError')); } }
  async function continueWithGoogle(requested = true) {
    if (requested) setMessage('');
    const clientId = import.meta.env.VITE_GOOGLE_CLIENT_ID as string | undefined;
    const google = (window as Window & { google?: any }).google;
    if (!clientId || !google?.accounts?.id) { if (requested) setMessage(t('authGoogleConfig')); return; }
    google.accounts.id.initialize({ client_id: clientId, callback: async (response: { credential: string }) => {
      try {
        const { active, password: newPassword, confirmation: repeated } = recovery.current;
        if (active && newPassword.length < 6) { setMessage(t('authPasswordShort')); return; }
        if (active && newPassword !== repeated) { setMessage(t('authPasswordMismatch')); return; }
        const user = active ? await resetPasswordWithGoogle(response.credential, newPassword) : await googleLogin(response.credential); if (user.token) localStorage.setItem('hora-menos.auth-token', user.token); onAuthenticated(user); }
      catch (error) { setMessage(error instanceof Error ? translateServerMessage(error.message, language) : t('authGoogleError')); }
    }});
    if (googleButtonRef.current) {
      googleButtonRef.current.replaceChildren();
      google.accounts.id.renderButton(googleButtonRef.current, { theme: 'outline', size: 'large', width: 320, text: 'continue_with', locale: language });
    }
  }
  useEffect(() => {
    if (mode !== 'register') void continueWithGoogle(false);
  }, [mode, language]);
  return <dialog ref={dialogRef} className="auth-dialog" open role="dialog" aria-modal="true" aria-labelledby="auth-title" onKeyDown={(event) => { if (event.key === 'Escape') onClose(); }}><section className="auth-panel"><button className="dialog-close" type="button" aria-label={t('authClose')} onClick={onClose}>×</button><p className="auth-kicker">{t('authKicker')}</p><h2 id="auth-title">{mode === 'login' ? t('authLoginTitle') : mode === 'recover' ? t('authForgotTitle') : t('authRegisterTitle')}</h2><p className="auth-description">{mode === 'login' ? t('authLoginDescription') : mode === 'recover' ? t('authForgotDescription') : t('authRegisterDescription')}</p><form onSubmit={submit} onKeyDown={(event) => { if (mode === 'recover' && event.key === 'Enter') { event.preventDefault(); event.currentTarget.requestSubmit(); } }}>{mode === 'register' && <><label>{t('authFullName')}<input type="text" autoComplete="name" required value={fullName} onChange={e=>setFullName(e.target.value)} /></label><label>{t('authPhone')} <span className="optional">{t('optional')}</span><input type="tel" autoComplete="tel" value={phone} onChange={e=>setPhone(e.target.value)} /></label></>}{mode !== 'recover' && <label>{t('authEmail')}<input type="email" autoFocus autoComplete="email" required value={email} onChange={e=>setEmail(e.target.value)} /></label>}<label>{mode === 'recover' ? t('authNewPassword') : t('authPassword')}<input type="password" autoComplete={mode === 'login' ? 'current-password' : 'new-password'} minLength={6} required value={password} onChange={e=>setPassword(e.target.value)} /></label>{mode !== 'login' && <label>{t('authConfirmPassword')}<input type="password" autoComplete="new-password" minLength={6} required value={confirmation} onChange={e=>setConfirmation(e.target.value)} /></label>}{success && <p className="form-success" role="status">{translateServerMessage(success, language)}</p>}{message && <p className="form-error" role="alert">{message}</p>}{mode !== 'recover' && <button className="primary" type="submit">{mode === 'login' ? t('authEnter') : t('authRegisterTitle')}</button>}</form>{mode === 'login' && <button className="text-button" type="button" onClick={()=>{setMode('recover');setPassword('');setConfirmation('');setMessage('');setSuccess('');}}>{t('authForgot')}</button>}{mode !== 'register' && <>{mode === 'login' && <div className="auth-divider" aria-hidden="true"><span>{t('authOr')}</span></div>}<div ref={googleButtonRef} className="google-login" aria-label={t("authGoogle")} /><button className="secondary google-login" type="button" onClick={() => void continueWithGoogle()}><svg className="google-logo" viewBox="0 0 24 24" aria-hidden="true"><path fill="#4285F4" d="M21.35 12.27c0-.72-.06-1.42-.18-2.09H12v3.96h5.24a4.48 4.48 0 0 1-1.94 2.94v2.45h3.14c1.84-1.69 2.91-4.18 2.91-7.26Z"/><path fill="#34A853" d="M12 21.75c2.64 0 4.86-.87 6.48-2.36l-3.14-2.45c-.87.58-1.98.92-3.34.92-2.56 0-4.73-1.73-5.51-4.06H3.25v2.53A9.79 9.79 0 0 0 12 21.75Z"/><path fill="#FBBC05" d="M6.49 13.8a5.88 5.88 0 0 1 0-3.6V7.67H3.25v2.53C7.27 7.87 9.44 6.14 12 6.14Z"/><path fill="#EA4335" d="M12 6.14c1.44 0 2.73.5 3.75 1.49l2.81-2.81C16.85 3.13 14.63 2.25 12 2.25a9.79 9.79 0 0 0-8.75 5.42l3.24 2.53C7.27 7.87 9.44 6.14 12 6.14Z"/></svg><span>{t('authGoogle')}</span></button></>}<button className="text-button" type="button" onClick={()=>{setMode(mode === 'login' ? 'register' : 'login');setPassword('');setConfirmation('');setMessage('');setSuccess('');}}>{mode === 'login' ? t('authCreateAccount') : mode === 'recover' ? t('authBackToLogin') : t('authExistingAccount')}</button></section></dialog>;
}

function PrivateArea({ auth, catalog }: { auth: AuthUser; catalog: Catalog | null }) {
  const { t, language } = useI18n();
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'error'>('loading');
  const failureText = (error: unknown, fallback: string) => error instanceof Error ? translateServerMessage(error.message, language) : t(fallback);
  const [trips, setTrips] = useState<PrivateTrip[]>([]); const [invitations, setInvitations] = useState<TripInvitation[]>([]); const [busy, setBusy] = useState<string | null>(null); const [tripTab, setTripTab] = useState<'active' | 'past'>('active');
  const islandName = (id: string) => catalog?.islands.find((island) => island.id === id)?.name ?? id;
  async function refresh() { if (!auth.token) return; const [nextTrips, nextInvitations] = await Promise.all([getPrivateTrips(auth.token), getInvitations(auth.token)]); setTrips(nextTrips); setInvitations(nextInvitations); }
  async function respondInvitation(participantId: string, accepted: boolean) {
    if (!auth.token) return;
    try {
      if (accepted) await acceptInvitation(auth.token, participantId);
      else await rejectInvitation(auth.token, participantId);
      await refresh();
    } catch (error) {
      window.alert(failureText(error, 'invitationError'));
    }
  }
  function load() { setLoadState('loading'); refresh().then(() => setLoadState('ready')).catch(() => setLoadState('error')); }
  useEffect(load, [auth.token]);
  async function recalculate(trip: PrivateTrip) { if (!auth.token) return; setBusy(trip.id); try { const result = await planPrivateTrip(auth.token, trip.id); if (!result.alternatives.length) throw new Error(t('noCompatibleTrip')); await updatePrivateTrip(auth.token, trip.id, {...trip.request, routeStale:false}, result.alternatives[0], trip.shared, trip.name); await refresh(); } catch (error) { window.alert(failureText(error, 'recalcError')); } finally { setBusy(null); } }
  async function removeTrip(trip: PrivateTrip) {
    if (!auth.token || !window.confirm(t('deleteTripConfirm'))) return;
    try { await deletePrivateTrip(auth.token, trip.id); setTrips(current => current.filter(item => item.id !== trip.id)); }
    catch (error) { window.alert(failureText(error, 'deleteError')); }
  }
  const visibleTrips = trips.filter((trip) => Boolean(trip.route));
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Atlantic/Canary' }).format(new Date());
  const activeTrips = visibleTrips.filter((trip) => !trip.request.endDate || trip.request.endDate >= today);
  const pastTrips = visibleTrips.filter((trip) => Boolean(trip.request.endDate && trip.request.endDate < today));
  const displayTrips = tripTab === 'active' ? activeTrips : pastTrips;
  const heading = <div className="panel-heading"><h2 id="private-title">{t('myTrips')}</h2><span>{auth.email}</span></div>;
  if (loadState !== 'ready') return <section className="private-area" aria-labelledby="private-title">
    {heading}
    {loadState === 'loading' ? <p className="hint" role="status">{t('loadingTrips')}</p>
      : <div className="load-error"><p className="form-error" role="alert">{t('tripsError')}</p><button className="secondary" type="button" onClick={load}>{t('retry')}</button></div>}
  </section>;
  return <section className="private-area" id="area-privada" aria-labelledby="private-title">
    {heading}
    <div className="trip-tabs" role="tablist" aria-label={t('myTrips')}>
      <button type="button" role="tab" aria-selected={tripTab === 'active'} className={tripTab === 'active' ? 'trip-tab active' : 'trip-tab'} onClick={() => setTripTab('active')}>{t('activeTrips')} ({activeTrips.length})</button>
      <button type="button" role="tab" aria-selected={tripTab === 'past'} className={tripTab === 'past' ? 'trip-tab active' : 'trip-tab'} onClick={() => setTripTab('past')}>{t('pastTrips')} ({pastTrips.length})</button>
    </div>
    {invitations.length > 0 && <section className="invitations" aria-label={t('invitations')}><h3>{t('invitations')}</h3>{invitations.map(inv => <div className="invitation" key={inv.participantId}><span><strong>{inv.tripName}</strong> · {inv.alias}</span><span><button className="secondary" type="button" onClick={()=>respondInvitation(inv.participantId, true)}>{t('accept')}</button><button className="text-button" type="button" onClick={()=>respondInvitation(inv.participantId, false)}>{t('reject')}</button></span></div>)}</section>}
    {displayTrips.length === 0 ? <p className="hint">{t('noTrips')}</p> : <><h3 className="saved-count">{displayTrips.length} {displayTrips.length === 1 ? t('savedTrip') : t('savedTrips')}</h3><ul className="saved-list">{displayTrips.map((trip) => {
      const displayName = trip.name && trip.name !== 'Viaje pendiente' ? trip.name : `Viaje ${islandName(trip.request.origin)} → ${islandName(trip.request.destination)}`;
      const needsRecalculation = trip.request.routeStale || !trip.route;
      return <li key={trip.id} className={trip.route ? 'saved-complete-trip' : undefined}>
        <div className="saved-trip-content">
          <p className="saved-trip-name"><strong>{displayName}</strong><span className={trip.shared ? 'trip-visibility is-shared' : 'trip-visibility'}>{trip.shared ? t('sharedWith') : t('privateTrip')}</span></p>
          {trip.route ? <div className="saved-route"><Results result={{ status: 'SOLUTION_FOUND', alternatives: [trip.route] }} busy={false} islandName={islandName} draft={{ ...trip.request, visits: trip.request.visits ?? [] }} fromSaved onSave={() => undefined} /></div> : <p className="stale-trip" role="status">{t('staleTrip')}</p>}
          {trip.request.routeStale && <p className="stale-trip" role="status">{t('stalePending')}</p>}
        </div>
        <span className="saved-trip-actions">
          {needsRecalculation && <button className="secondary" type="button" disabled={busy===trip.id} onClick={()=>recalculate(trip)}>{busy===trip.id ? t('recalculate') + '…' : t('recalculate')}</button>}
          <button className="remove saved-delete" type="button" aria-label={t('deleteTrip')} title={t('deleteTrip')} onClick={()=>removeTrip(trip)}><span aria-hidden="true" className="trash-icon">🗑</span></button>
        </span>
      </li>;
    })}</ul></>}
  </section>;
}

function SettingsPage({ auth, onUpdated }: { auth: AuthUser; onUpdated: (user: AuthUser) => void }) {
  const { t, language } = useI18n();
  const [fullName, setFullName] = useState(auth.fullName ?? '');
  const [phone, setPhone] = useState(auth.phone && !auth.phone.includes('@') ? auth.phone : '');
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [newPasswordConfirmation, setNewPasswordConfirmation] = useState('');
  const [message, setMessage] = useState('');
  const [failed, setFailed] = useState(false);
  const fail = (text: string) => { setFailed(true); setMessage(text); };
  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!auth.token) return;
    if (newPassword && newPasswordConfirmation && newPassword !== newPasswordConfirmation) { fail(t('passwordMismatch')); return; }
    const written = [currentPassword, newPassword, newPasswordConfirmation].filter(Boolean).length;
    if (written > 0 && written < 3) { fail(t('passwordIncomplete')); return; }
    try { const user = await updateProfile(auth.token, { fullName, phone, currentPassword, newPassword }); onUpdated(user); setCurrentPassword(''); setNewPassword(''); setNewPasswordConfirmation(''); setFailed(false); setMessage(t('profileUpdated')); }
    catch (error) { fail(error instanceof Error ? translateServerMessage(error.message, language) : t('profileError')); }
  }
  return <main className="shell private-page"><div className="private-page-heading"><p className="eyebrow">{t('personalSpace')}</p><h1>{t('settings')}</h1><p>{t('settingsDescription')}</p></div><section className="account-settings panel"><form onSubmit={submit} autoComplete="off"><label>{t('fullName')}<input required minLength={2} name="fullName" autoComplete="name" value={fullName} onChange={event=>setFullName(event.target.value)}/></label><label>Email <span className="required-field">{t('required')}</span><input type="email" name="email" autoComplete="username" value={auth.email} readOnly aria-describedby="email-help"/></label><small id="email-help" className="hint">{t('emailHelp')}</small><label>{t('phone')} <span className="optional">{t('optional')}</span><input type="tel" name="phone" autoComplete="tel" inputMode="tel" value={phone} onChange={event=>setPhone(event.target.value)}/></label><hr/><p className="hint">{t('passwordHint')}</p><label>{t('currentPassword')}<input type="password" autoComplete="current-password" value={currentPassword} onChange={event=>setCurrentPassword(event.target.value)}/></label><label>{t('newPassword')} <span className="optional">{t('optional')}</span><input type="password" minLength={6} autoComplete="new-password" value={newPassword} onChange={event=>setNewPassword(event.target.value)}/></label><label>{t('repeatPassword')}<input type="password" minLength={6} autoComplete="new-password" value={newPasswordConfirmation} onChange={event=>setNewPasswordConfirmation(event.target.value)} /></label>{message && <p className={failed ? 'form-error' : 'form-success'} role={failed ? 'alert' : 'status'}>{message}</p>}<button className="primary" type="submit">{t('saveChanges')}</button></form></section></main>;
}

function InformationPage({ catalog }: { catalog: Catalog | null }) {
  const { t } = useI18n();
  const sourceFile = catalog?.source ? t('localCatalog') : null;
  const periodConnector = t('until');
  return <main className="shell information-page"><div className="private-page-heading"><p className="eyebrow">{t('infoKicker')}</p><h1>{t('infoTitle')}</h1><p>{t('infoIntro')}</p></div><div className="information-grid"><section className="panel"><h2>{t('infoAccessibility')}</h2><p>{t('infoAccessibilityBody')}</p><p>{t('infoAccessibilityBody2')}</p></section><section className="panel"><h2>{t('infoTransport')}</h2><p>{t('infoTransportBody')}</p><p>{t('infoTransportBody2')}</p><p>{t('timetableNotice')}</p></section><section className="panel"><h2>{t('infoCatalog')}</h2><p className="source-intro">{t('infoCatalogBody')}</p><dl className="info-list"><div><dt>{t('infoFile')}</dt><dd>{sourceFile ?? t('infoNoData')}</dd></div><div><dt>{t('infoLoaded')}</dt><dd>{catalog?.obtainedAt ?? t('infoNoData')}</dd></div><div><dt>{t('infoPeriod')}</dt><dd>{catalog?.validFrom ?? '—'} {periodConnector} {catalog?.validUntil ?? '—'}</dd></div><div><dt>{t('infoTimezone')}</dt><dd>{catalog?.timeZone ?? 'Atlantic/Canary'}</dd></div></dl><p className="hint">{t('infoHint')}</p></section><section className="panel"><h2>{t('infoImpact')}</h2><p>{t('infoImpactBody')}</p><p>{t('infoImpactBody2')}</p></section></div></main>;
}

function App() {
  const { t, language } = useI18n();
  type Page = 'home' | 'private' | 'settings' | 'information' | 'not-found';
  const pageFromPath = (): Page => {
    const path = window.location.pathname.replace(/\/$/, '');
    return path === '' || path === '/' ? 'home' : path === '/mis-viajes' ? 'private' : path === '/configuracion' ? 'settings' : path === '/informacion' ? 'information' : 'not-found';
  };
  const [catalog, setCatalog] = useState<Catalog | null>(null);
  const [error, setError] = useState('');
  const [auth, setAuth] = useState<AuthUser | null>(null);
  const [authLoading, setAuthLoading] = useState(() => Boolean(localStorage.getItem('hora-menos.auth-token')));
  const [sessionFailed, setSessionFailed] = useState(false);
  const [sessionAttempt, setSessionAttempt] = useState(0);
  const accountRef = useRef<HTMLDivElement>(null);
  const [showLogin, setShowLogin] = useState(false);
  const [page, setPage] = useState<Page>(pageFromPath);
  const [accountOpen, setAccountOpen] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const carouselRef = useRef<HTMLDivElement>(null);
  const carouselIndex = useRef(0);
  const [carouselPaused, setCarouselPaused] = useState(false);

  function navigate(nextPage: Page, replace = false) {
    const paths: Record<Page, string> = { home: '/', private: '/mis-viajes', settings: '/configuracion', information: '/informacion', 'not-found': '/404' };
    const path = paths[nextPage];
    window.history[replace ? 'replaceState' : 'pushState']({}, '', path);
    setPage(nextPage);
  }

  function moveCarousel(direction: number) {
    const track = carouselRef.current;
    const firstSlide = track?.querySelector<HTMLElement>('.island-card');
    if (!track || !firstSlide) return;
    const nextIndex = carouselIndex.current + direction;
    if (direction > 0 && nextIndex >= 8) {
      carouselIndex.current = 8;
      track.scrollTo({ left: 8 * (firstSlide.offsetWidth + 14), behavior: 'smooth' });
      window.setTimeout(() => {
        carouselIndex.current = 0;
        track.scrollTo({ left: 0, behavior: 'auto' });
      }, 520);
      return;
    }
    carouselIndex.current = Math.max(0, nextIndex);
    track.scrollTo({ left: carouselIndex.current * (firstSlide.offsetWidth + 14), behavior: 'smooth' });
  }

  useEffect(() => {
    const onPopState = () => setPage(pageFromPath());
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    getCatalog(controller.signal).then((nextCatalog) => {
      setCatalog(nextCatalog);
      setError('');
    }).catch((failure: Error) => {
      if (!controller.signal.aborted) setError(failure.message);
    });
    return () => controller.abort();
  }, [attempt]);

  useEffect(() => {
    const token = localStorage.getItem('hora-menos.auth-token');
    if (!token) { setAuthLoading(false); return; }
    setAuthLoading(true);
    setSessionFailed(false);
    getCurrentUser(token).then((user) => { setAuth(user); if (user.token) localStorage.setItem('hora-menos.auth-token', user.token); }).catch((failure) => {
      // Solo un 401 significa que la sesión ya no vale; un corte del servidor no.
      if (failure instanceof PlanningError && failure.status === 401) localStorage.removeItem('hora-menos.auth-token');
      else setSessionFailed(true);
    }).finally(() => setAuthLoading(false));
  }, [sessionAttempt]);

  useEffect(() => {
    if (!sessionFailed || auth) return;
    const timer = window.setTimeout(() => setSessionAttempt((value) => value + 1), 15_000);
    return () => window.clearTimeout(timer);
  }, [sessionFailed, auth]);

  useEffect(() => {
    if (!accountOpen) return;
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      setAccountOpen(false);
      accountRef.current?.querySelector<HTMLButtonElement>('.login-button')?.focus();
    };
    const closeOutside = (event: MouseEvent) => { if (!accountRef.current?.contains(event.target as Node)) setAccountOpen(false); };
    document.addEventListener('keydown', closeOnEscape);
    document.addEventListener('mousedown', closeOutside);
    return () => { document.removeEventListener('keydown', closeOnEscape); document.removeEventListener('mousedown', closeOutside); };
  }, [accountOpen]);

  const sessionNotice = <div className="load-error"><p className="form-error" role="alert">{t('sessionError')}</p><button className="secondary" type="button" onClick={() => setSessionAttempt((value) => value + 1)}>{t('retry')}</button></div>;

  useEffect(() => {
    if (carouselPaused) return;
    const timer = window.setInterval(() => {
      moveCarousel(1);
    }, 4500);
    return () => window.clearInterval(timer);
  }, [carouselPaused]);

  return (
    <>
      <div className="app-shell">
      <header className="site-header">
        <div className="shell header-inner">
          <a className="brand" href="/" onClick={(event) => { event.preventDefault(); navigate('home'); }}><img className="brand-logo" src="/logo-hora-menos.webp" alt="Hora menos en Canarias" /></a>
          <LanguageSelector />
          <div className="account-anchor" ref={accountRef}>
          <button className={`secondary login-button${auth ? ' logged-in' : ''}`} type="button" aria-label={auth ? `${t('sessionStarted')}: ${auth.email}` : t('login')} title={auth ? `${t('sessionStarted')}: ${auth.email}` : t('login')} onClick={()=>auth ? setAccountOpen(!accountOpen) : setShowLogin(!showLogin)}>
            <svg className="user-icon" viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="8" r="3.5"/><path d="M4.5 20c.8-4 3.3-6 7.5-6s6.7 2 7.5 6"/></svg>
          </button>
          {auth && accountOpen && <div className="account-menu" role="menu"><p className="account-email">{auth.email}</p><button type="button" role="menuitem" onClick={() => { navigate('private'); setAccountOpen(false); }}>{t('myTrips')}</button><button type="button" role="menuitem" onClick={() => { navigate('settings'); setAccountOpen(false); }}>{t('settings')}</button><button type="button" role="menuitem" className="account-logout" onClick={() => { localStorage.removeItem('hora-menos.auth-token'); setAuth(null); navigate('home'); setAccountOpen(false); }}>{t('logout')}</button></div>}
          </div>
        </div>
      </header>
      {showLogin && !auth && <LoginPanel onClose={()=>setShowLogin(false)} onAuthenticated={(user)=>{setAuth(user);setShowLogin(false);setAccountOpen(false);}} />}
      {page === 'private' ? <main className="shell private-page" id="area-privada"><div className="private-page-heading"><p className="eyebrow">{t('personalSpace')}</p><h1>{t('myTrips')}</h1><p>{t('personalDescription')}</p></div>{authLoading ? <p className="hint auth-loading" role="status">{t('checkingSession')}</p> : auth ? <PrivateArea auth={auth} catalog={catalog} /> : sessionFailed ? sessionNotice : <section className="private-login-prompt"><h2>{t('loginContinue')}</h2><p>{t('sharedTripsHelp')}</p><button className="primary" type="button" onClick={() => setShowLogin(true)}>{t('login')}</button></section>}</main> : page === 'settings' ? (authLoading ? <main className="shell private-page"><p className="hint auth-loading" role="status">{t('checkingSession')}</p></main> : auth ? <SettingsPage auth={auth} onUpdated={setAuth} /> : <main className="shell private-page"><div className="private-page-heading"><h1>{t('settings')}</h1></div>{sessionFailed ? sessionNotice : <p>{t('loginContinue')}</p>}</main>) : page === 'information' ? <InformationPage catalog={catalog} /> : page === 'not-found' ? <main className="shell private-page"><div className="private-page-heading"><h1>{t('notFoundTitle')}</h1><p>{t('notFoundBody')}</p><button className="primary" type="button" onClick={() => navigate('home')}>{t('backHome')}</button></div></main> : <main className="shell" id="inicio">
        <section className="island-showcase" aria-labelledby="island-showcase-title">
          <div className="showcase-heading">
            <div>
              <p className="eyebrow">{t('discoverArchipelago')}</p>
              <h1 id="island-showcase-title" aria-label="Hora menos en Canarias"><span aria-hidden="true">Hora</span><span aria-hidden="true">menos</span><span aria-hidden="true">en Canarias</span></h1>
            </div>
          </div>
          <button className="carousel-arrow carousel-arrow-prev" type="button" aria-label={t('previousIsland')} onClick={() => moveCarousel(-1)}>
            <span aria-hidden="true">‹</span>
          </button>
          <div className="island-carousel" role="list" ref={carouselRef}>
            {([
              ['Tenerife', '/island-tenerife.webp', 'Mar y montaña'],
              ['Gran Canaria', '/island-gran-canaria.webp', 'Montañas y pueblos'],
              ['Lanzarote', '/island-lanzarote.webp', 'Paisaje volcánico'],
              ['Fuerteventura', '/island-fuerteventura.webp', 'Playas atlánticas'],
              ['La Palma', '/island-la-palma.webp', 'Naturaleza exuberante'],
              ['La Gomera', '/island-la-gomera.webp', 'Bosques y barrancos'],
              ['El Hierro', '/el-hierro-hero.webp', 'Costa volcánica'],
              ['La Graciosa', '/island-la-graciosa.webp', 'Calma y arena']
            ] as string[][]).concat([
              ['Tenerife', '/island-tenerife.webp', 'Mar y montaña'],
              ['Gran Canaria', '/island-gran-canaria.webp', 'Montañas y pueblos'],
              ['Lanzarote', '/island-lanzarote.webp', 'Paisaje volcánico'],
              ['Fuerteventura', '/island-fuerteventura.webp', 'Playas atlánticas'],
              ['La Palma', '/island-la-palma.webp', 'Naturaleza exuberante'],
              ['La Gomera', '/island-la-gomera.webp', 'Bosques y barrancos'],
              ['El Hierro', '/el-hierro-hero.webp', 'Costa volcánica'],
              ['La Graciosa', '/island-la-graciosa.webp', 'Calma y arena']
            ]).map(([name, image, caption], slideIndex) => (
              <article className="island-card" role="listitem" key={`${name}-${slideIndex}`} style={{ backgroundImage: `url('${image}')` }}>
                <div className="island-card-copy"><h2>{name}</h2><p>{islandCaptionTranslations[language]?.[name] ?? caption}</p></div>
              </article>
            ))}
          </div>
          <button className="carousel-arrow carousel-arrow-next" type="button" aria-label={t('nextIsland')} onClick={() => moveCarousel(1)}>
            <span aria-hidden="true">›</span>
          </button>
          <button className="carousel-pause" type="button" aria-label={carouselPaused ? t('resumeCarousel') : t('pauseCarousel')} onClick={() => setCarouselPaused((value) => !value)}>
            {carouselPaused ? '▶' : 'Ⅱ'}
          </button>
        </section>
        {catalog ? (
          <>
            <PlanningForm catalog={catalog} auth={auth} onRequestLogin={() => setShowLogin(true)} />
          </>
        ) : (
          <div className="panel">
            {error ? (
              <>
                <p role="alert">{translateServerMessage(error, language)}</p>
                <button className="secondary" onClick={() => {
                  setError('');
                  setAttempt(attempt + 1);
                }}>{t('retry')}</button>
              </>
            ) : <p role="status">{t('loadingPlanner')}</p>}
          </div>
        )}
      </main>}
      <footer className="site-footer"><div className="shell footer-inner"><span>Hora menos en Canarias</span><button className="footer-link" type="button" onClick={() => navigate('information')}>{t('footerInfo')}</button></div></footer>
      </div>
    </>
  );
}

class PlannerErrorBoundary extends Component<{ children: ReactNode }, { hasError: boolean }> {
  state = { hasError: false };

  static getDerivedStateFromError() {
    return { hasError: true };
  }

  componentDidCatch(error: Error) {
    console.error('Error al renderizar el planificador', error);
  }

  render() {
    if (!this.state.hasError) return this.props.children;
    const texts = statusTranslations[localStorage.getItem('hora-menos.language') ?? 'es'] ?? statusTranslations.es;
    return <main className="shell private-page"><section className="panel" role="alert"><h1>{texts.errorTitle}</h1><p>{texts.errorBody}</p><button className="primary" type="button" onClick={() => window.location.reload()}>{texts.reload}</button></section></main>;
  }
}

createRoot(document.getElementById('root')!).render(<PlannerErrorBoundary><I18nProvider><App /></I18nProvider></PlannerErrorBoundary>);

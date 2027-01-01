import { Fragment, useState } from 'react';
import type { Alternative, PlanRequest, PlanResult } from './api';
import { useI18n } from './i18n';
import { passengerName, routeIslands } from './trip';

export function shortDate(date: string) {
  const language = localStorage.getItem('hora-menos.language') || 'es';
  const locale = ({ es: 'es-ES', ca: 'ca-ES', en: 'en-GB', de: 'de-DE', fr: 'fr-FR' } as Record<string, string>)[language] || 'es-ES';
  return new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'short', timeZone: 'UTC' }).format(new Date(date.slice(0, 10) + 'T00:00:00Z'));
}

export function duration(minutes: number) {
  if (minutes < 60) return `${minutes} min`;
  const remainder = minutes % 60;
  return `${Math.floor(minutes / 60)} h${remainder ? ` ${remainder} min` : ''}`;
}

/** Conexiones largas: conviene avisar porque condicionan el día entero. */
const LONG_WAIT_MINUTES = 6 * 60;

function minutesBetween(from: string, to: string) {
  return Math.round((new Date(`${to}Z`).getTime() - new Date(`${from}Z`).getTime()) / 60000);
}

function tripDuration(minutes: number, day: string, days: string) {
  const wholeDays = Math.floor(minutes / 1440);
  const rest = minutes % 1440;
  if (!wholeDays) return duration(rest);
  return `${wholeDays} ${wholeDays === 1 ? day : days}${rest ? ` ${duration(rest)}` : ''}`;
}

/** Permite partir un correo largo por la arroba o los puntos, no por cualquier letra. */
function breakable(text: string) {
  return text.split(/(?<=[@.])/).map((part, index) => <Fragment key={index}>{index > 0 && <wbr />}{part}</Fragment>);
}

function estimatedLegEmissions(leg: Alternative['legs'][number]) {
  const minutes = (new Date(leg.arrival).getTime() - new Date(leg.departure).getTime()) / 60000;
  const factor = leg.mode === 'FLIGHT' ? 18 : 8;
  return Math.round(minutes / 60 * factor * 100) / 100;
}

function displayEmissionLegs(route: Alternative) {
  if (!route.passengerRoutes?.length) return route.legs.map((leg) => ({ leg, passengers: 1 }));
  const counts = new Map<string, { leg: Alternative['legs'][number]; passengers: number }>();
  for (const passenger of route.passengerRoutes) {
    for (const leg of passenger.legs) {
      const key = `${leg.id}|${leg.departure}|${leg.arrival}`;
      const current = counts.get(key);
      if (current) current.passengers += 1;
      else counts.set(key, { leg, passengers: 1 });
    }
  }
  return [...counts.values()];
}

function displayTerminal(terminal: string) {
  const names: Record<string, string> = {
    LPA: 'Gran Canaria (LPA)', TFN: 'Tenerife Norte (TFN)', TFS: 'Tenerife Sur (TFS)',
    FUE: 'Fuerteventura (FUE)', ACE: 'Lanzarote (ACE)', SPC: 'La Palma (SPC)',
    GMZ: 'La Gomera (GMZ)', VDE: 'El Hierro (VDE)',
  };
  return names[terminal.trim().toUpperCase()] ?? terminal;
}

function routeHighlight(route: Alternative, language = 'es') {
  const modes = [...new Set((route.passengerRoutes?.flatMap((passenger) => passenger.legs) ?? route.legs).map((leg) => leg.mode))];
  const labels = ({ es: ['Ferri', 'avión', 'Solo avión', 'Solo ferri'], ca: ['Ferri', 'avió', 'Només avió', 'Només ferri'], en: ['Ferry', 'flight', 'Flight only', 'Ferry only'], de: ['Fähre', 'Flug', 'Nur Flug', 'Nur Fähre'], fr: ['Ferry', 'avion', 'Avion uniquement', 'Ferry uniquement'] } as Record<string, string[]>)[language] ?? ['Ferri', 'avión', 'Solo avión', 'Solo ferri'];
  return modes.length === 2 ? `${labels[0]} + ${labels[1]}` : modes[0] === 'FLIGHT' ? labels[2] : labels[3];
}

function stayAdjustment(route: Alternative, visits: PlanRequest['visits'], origin: string, startDate: string, endDate: string, islandName: (id: string) => string, wording: string) {
  const legs = [...(route.passengerRoutes?.[0]?.legs ?? route.legs)].sort((a, b) => a.departure.localeCompare(b.departure));
  const changes: string[] = [];
  for (const visit of visits) {
    const arrivalDate = visit.island === origin
      ? startDate
      : legs.find((leg) => leg.destination === visit.island)?.arrival.slice(0, 10);
    if (!arrivalDate) continue;
    const departureDate = legs.find((leg) => leg.origin === visit.island && leg.departure.slice(0, 10) >= arrivalDate)?.departure.slice(0, 10) ?? endDate;
    const actual = Math.max(0, Math.round((new Date(`${departureDate}T00:00:00Z`).getTime() - new Date(`${arrivalDate}T00:00:00Z`).getTime()) / 86400000));
    if (actual > visit.nights) changes.push(`${islandName(visit.island)}: ${wording.replace('{asked}', String(visit.nights)).replace('{actual}', String(actual))}`);
  }
  return changes.length ? changes.join(' · ') : null;
}

const resultLabels: Record<string, Record<string, string>> = {
  es: { savedTrip: 'viaje guardado', savedTrips: 'viajes guardados', ferry: 'Ferri', flight: 'Avión', passengers: 'Pasajeros:', arrival: 'llegada', night: 'noche', nights: 'noches', in: 'en', noTransport: 'Estancia sin desplazamientos', emptyRoute: 'No hay trayectos que mostrar porque el viaje se realiza íntegramente en', score: 'Puntuación', multiple: 'Varios trayectos', breakdown: 'Desglose ambiental', estimated: 'estimados', option: 'Opción', recommended: 'Recomendada', foundOne: '1 opción encontrada', foundMany: 'opciones encontradas', localTime: 'Hora local canaria', methodTitle: 'Cómo se ordenan las alternativas', save: 'Guardar en mi cuenta', share: 'Compartir viaje', noSolution: 'No hay una combinación viable que respete las noches solicitadas y los horarios disponibles. Prueba con más días, menos noches o diferentes medios de transporte.' },
  ca: { savedTrip: 'viatge guardat', savedTrips: 'viatges guardats', ferry: 'Ferri', flight: 'Avió', passengers: 'Passatgers:', arrival: 'arribada', night: 'nit', nights: 'nits', in: 'a', noTransport: 'Estada sense desplaçaments', emptyRoute: 'No hi ha trajectes per mostrar perquè el viatge es fa íntegrament a', score: 'Puntuació', multiple: 'Diversos trajectes', breakdown: 'Desglossament ambiental', estimated: 'estimats', option: 'Opció', recommended: 'Recomanada', foundOne: '1 opció trobada', foundMany: 'opcions trobades', localTime: 'Hora local canària', methodTitle: 'Com s’ordenen les alternatives', save: 'Desar al meu compte', share: 'Compartir viatge', noSolution: 'No hi ha una combinació viable que respecti les nits sol·licitades i els horaris disponibles.' },
  en: { savedTrip: 'saved trip', savedTrips: 'saved trips', ferry: 'Ferry', flight: 'Flight', passengers: 'Passengers:', arrival: 'arrival', night: 'night', nights: 'nights', in: 'in', noTransport: 'Stay without transfers', emptyRoute: 'There are no journeys to show because the trip takes place entirely on', score: 'Score', multiple: 'Several journeys', breakdown: 'Environmental breakdown', estimated: 'estimated', option: 'Option', recommended: 'Recommended', foundOne: '1 option found', foundMany: 'options found', localTime: 'Canary local time', methodTitle: 'How alternatives are ordered', save: 'Save to my account', share: 'Share trip', noSolution: 'No viable combination respects the requested stays and available schedules. Try more days, fewer nights or different transport modes.' },
  de: { savedTrip: 'gespeicherte Reise', savedTrips: 'gespeicherte Reisen', ferry: 'Fähre', flight: 'Flug', passengers: 'Reisende:', arrival: 'Ankunft', night: 'Nacht', nights: 'Nächte', in: 'in', noTransport: 'Aufenthalt ohne Fahrten', emptyRoute: 'Keine Fahrten anzuzeigen, da die Reise vollständig auf', score: 'Punktzahl', multiple: 'Mehrere Fahrten', breakdown: 'Umweltbilanz', estimated: 'geschätzt', option: 'Option', recommended: 'Empfohlen', foundOne: '1 Option gefunden', foundMany: 'Optionen gefunden', localTime: 'Ortszeit auf den Kanaren', methodTitle: 'So werden Alternativen geordnet', save: 'In meinem Konto speichern', share: 'Reise teilen', noSolution: 'Keine passende Kombination für die gewünschten Aufenthalte und verfügbaren Fahrpläne.' },
  fr: { savedTrip: 'voyage enregistré', savedTrips: 'voyages enregistrés', ferry: 'Ferry', flight: 'Avion', passengers: 'Passagers :', arrival: 'arrivée', night: 'nuit', nights: 'nuits', in: 'à', noTransport: 'Séjour sans déplacement', emptyRoute: 'Aucun trajet à afficher, car le voyage se déroule entièrement à', score: 'Score', multiple: 'Plusieurs trajets', breakdown: 'Bilan environnemental', estimated: 'estimés', option: 'Option', recommended: 'Recommandée', foundOne: '1 option trouvée', foundMany: 'options trouvées', localTime: 'Heure locale des Canaries', methodTitle: 'Classement des alternatives', save: 'Enregistrer dans mon compte', share: 'Partager le voyage', noSolution: 'Aucune combinaison ne respecte les séjours demandés et les horaires disponibles.' },
};

function Route({ route, index, islandName, commonRoute, origin, startDate, endDate, visits, passengers, onSave, fromSaved, allowSharing, signedIn }: {
  route: Alternative;
  index: number;
  islandName: (id: string) => string;
  commonRoute: string[];
  origin: string;
  startDate: string;
  endDate: string;
  visits: PlanRequest['visits'];
  passengers: NonNullable<PlanRequest['passengerConstraints']>;
  onSave: (route: Alternative, shared: boolean) => void;
  fromSaved?: boolean;
  allowSharing: boolean;
  signedIn: boolean;
}) {
  const { language, t } = useI18n();
  const labels: Record<string, string> = { ...resultLabels[language], save: signedIn ? resultLabels[language].save : t('saveNeedsLogin') };
  const timelineLabel = language === 'en' ? 'Trip timeline' : language === 'ca' ? 'Línia temporal del viatge' : language === 'de' ? 'Reisezeitplan' : language === 'fr' ? 'Chronologie du voyage' : 'Línea temporal del viaje';
  const transportLabel = language === 'en' ? 'Transport used' : language === 'ca' ? 'Mitjans utilitzats' : language === 'de' ? 'Verwendete Verkehrsmittel' : language === 'fr' ? 'Transports utilisés' : 'Medios utilizados';
  const passengerWord = (passengerCount: number) => passengerCount === 1 ? t('passengerOne') : t('passengerMany');
  const [shared, setShared] = useState(false);
  const routeSummary = commonRoute.map(islandName).join(' → ');
  const stayWarning = stayAdjustment(route, visits, origin, startDate, endDate, islandName, t('requestedStay'));
  const firstLeg = route.legs[0] ?? route.passengerRoutes?.flatMap((passenger) => passenger.legs)[0];
  if (!firstLeg) {
    const stayDays = Math.max(0, Math.round((new Date(`${endDate}T00:00:00Z`).getTime() - new Date(`${startDate}T00:00:00Z`).getTime()) / 86400000));
    return <details className={index === 0 ? 'route featured-route' : 'route'} open={index === 0}>
      <summary>
        <span className="route-title">
          <strong className="route-islands">{routeSummary || islandName(origin)}</strong>
          <span className="route-transport">{labels.noTransport}</span>
          <span className="route-passengers">{stayDays} {stayDays === 1 ? labels.night : labels.nights} {labels.in} {islandName(origin)}</span>
          <span className="route-dates">{shortDate(startDate)} – {shortDate(endDate)}</span>
        </span>
      </summary>
      <div className="route-empty" role="status">{labels.emptyRoute} {islandName(origin)}.</div>
      {!fromSaved && <div className="route-footer">
        {allowSharing && <label className="share-choice"><input type="checkbox" checked={shared} onChange={(event) => setShared(event.target.checked)} /> {labels.share}</label>}
        <button className="secondary" type="button" onClick={() => onSave(route, shared)}>{labels.save}</button>
      </div>}
    </details>;
  }
  const coordinated = Boolean(route.passengerRoutes?.length);
  const allRouteLegs = (route.passengerRoutes?.flatMap((passenger) => passenger.legs) ?? route.legs)
    .slice().sort((a, b) => a.departure.localeCompare(b.departure));
  const firstDeparture = allRouteLegs[0]?.departure ?? `${startDate}T00:00`;
  const lastArrival = allRouteLegs.slice().sort((a, b) => a.arrival.localeCompare(b.arrival)).at(-1)?.arrival ?? `${endDate}T23:59`;
  const displayPassengerName = (id: string) => passengerName(id, passengers) || t('passengerOne');
  const passengerOccurrences = new Map<string, number>();
  const passengerLabels = route.passengerRoutes?.map((passenger) => {
    const name = displayPassengerName(passenger.passengerId);
    const matches = passengers.filter((candidate) => (candidate.alias || candidate.id) === name);
    const occurrence = passengerOccurrences.get(name) ?? 0;
    passengerOccurrences.set(name, occurrence + 1);
    if (matches.length > 1) {
      const candidate = matches[occurrence];
      return candidate?.email ? `${name} (${candidate.email})` : name;
    }
    return name;
  }) ?? [];
  const passengerNames = passengerLabels.join(', ');
  const passengerConjunction = ` ${t('and')} `;
  const passengerLabelById = new Map((route.passengerRoutes ?? []).map((passenger, passengerIndex) => [passenger.passengerId, passengerLabels[passengerIndex] ?? displayPassengerName(passenger.passengerId)]));
  const displayPassengerLabel = (id: string) => passengerLabelById.get(id) ?? displayPassengerName(id);
  const renderLegs = (legs: Alternative['legs']) => <ol className="legs">
    {legs.map((leg, legIndex) => {
      const comparedDates = route.passengerRoutes?.map((passenger) => passenger.legs[legIndex]?.departure).filter(Boolean) ?? [];
      const dateDiffers = comparedDates.some((date) => date.slice(0, 10) !== comparedDates[0]?.slice(0, 10));
      return (
      <li key={leg.id}>
        <div className="leg-heading">
          <strong>{leg.mode === 'FERRY' ? labels.ferry : labels.flight}</strong>
          <span className={dateDiffers ? 'date-difference' : ''} >{shortDate(leg.departure)}</span>
        </div>
        <div className="leg-stop"><time dateTime={leg.departure}>{leg.departure.slice(11, 16)}</time><span>{displayTerminal(leg.departureTerminal)}</span></div>
        <div className="leg-stop"><time dateTime={leg.arrival}>{leg.arrival.slice(11, 16)}</time><span>{displayTerminal(leg.arrivalTerminal)}</span></div>
        <small>{leg.operator}{leg.source ? ` · fuente: ${leg.source}` : ''}</small>
      </li>
      );
    })}
  </ol>;
  const renderTimeline = () => {
    const entries = route.passengerRoutes!.flatMap((passenger) => passenger.legs.map((leg) => ({
      passengerId: passenger.passengerId,
      leg,
    })));
    const groupedEntries = entries.reduce((groups, entry) => {
      const key = [entry.leg.id, entry.leg.departure, entry.leg.arrival, entry.leg.mode].join('|');
      const group = groups.get(key) ?? { leg: entry.leg, passengerIds: [] as string[] };
      group.passengerIds.push(entry.passengerId);
      groups.set(key, group);
      return groups;
    }, new Map<string, { leg: Alternative['legs'][number]; passengerIds: string[] }>());
    const grouped = [...groupedEntries.values()].sort((a, b) => a.leg.departure.localeCompare(b.leg.departure));
    const days = grouped.reduce((groups, entry) => {
      const date = entry.leg.departure.slice(0, 10);
      const day = groups.get(date) ?? [];
      day.push(entry);
      groups.set(date, day);
      return groups;
    }, new Map<string, (typeof grouped)[number][]>());
    const displayedStayLabels = new Set<string>();
    const displayedStayIslands = new Set<string>();
    const firstLeg = route.passengerRoutes!.flatMap((passenger) => passenger.legs)
      .sort((a, b) => a.departure.localeCompare(b.departure))[0];
    const initialNights = firstLeg
      ? Math.round((new Date(`${firstLeg.departure.slice(0, 10)}T00:00:00Z`).getTime()
        - new Date(`${startDate}T00:00:00Z`).getTime()) / 86400000)
      : 0;
    const initialStay = initialNights > 0
      ? `${initialNights} ${initialNights === 1 ? labels.night : labels.nights} ${labels.in} ${islandName(origin)}`
      : '';
    if (initialStay) {
      displayedStayLabels.add(initialStay);
      displayedStayIslands.add(origin);
    }
    return <section className="timeline" aria-label={timelineLabel}>
      <div className="timeline-legend" aria-label={transportLabel}>
        {['FERRY', 'FLIGHT'].filter((mode) => entries.some((entry) => entry.leg.mode === mode)).map((mode) => (
          <span key={mode} className={`mode-badge ${mode === 'FERRY' ? 'ferry-badge' : 'flight-badge'}`}>
            {mode === 'FERRY' ? labels.ferry : labels.flight}
          </span>
        ))}
      </div>
      {initialStay && <div className="timeline-stay"><strong>{initialStay}</strong></div>}
      {[...days].map(([date, dayEntries], dayIndex) => {
        const nextDay = [...days][dayIndex + 1];
        const dayOrigin = dayEntries[0]?.leg.origin;
        const dayDestination = dayEntries.at(-1)?.leg.destination;
        const stayDetails = nextDay ? route.passengerRoutes!.map((passenger) => {
          const lastLeg = passenger.legs.filter((leg) => leg.departure.startsWith(date)).at(-1);
          const nextLeg = passenger.legs.find((leg) => leg.departure > (lastLeg?.departure ?? ''));
          if (!lastLeg || !nextLeg || !commonRoute.includes(lastLeg.destination)) return null;
          const nights = Math.round((new Date(`${nextLeg.departure.slice(0, 10)}T00:00:00Z`).getTime() - new Date(`${lastLeg.arrival.slice(0, 10)}T00:00:00Z`).getTime()) / 86400000);
          return nights > 0 ? `${nights} ${nights === 1 ? labels.night : labels.nights} ${labels.in} ${islandName(lastLeg.destination)}` : null;
        }).filter((stay): stay is string => Boolean(stay)) : [];
        if (!nextDay) {
          route.passengerRoutes!.forEach((passenger) => {
            const finalLeg = passenger.legs.at(-1);
            // Al volver a casa el viaje ha terminado: los días libres que queden
            // en el intervalo no son noches de estancia.
            if (!finalLeg || finalLeg.destination === origin
              || !visits.some((visit) => visit.island === finalLeg.destination)) return;
            const nights = Math.round((new Date(`${endDate}T00:00:00Z`).getTime()
              - new Date(`${finalLeg.arrival.slice(0, 10)}T00:00:00Z`).getTime()) / 86400000);
            if (nights > 0 && !displayedStayIslands.has(finalLeg.destination)) {
              stayDetails.push(`${nights} ${nights === 1 ? labels.night : labels.nights} ${labels.in} ${islandName(finalLeg.destination)}`);
            }
          });
        }
        const uniqueStays = [...new Set(stayDetails)].filter((stay) => {
          if (displayedStayLabels.has(stay)) return false;
          displayedStayLabels.add(stay);
          return true;
        });
        stayDetails.forEach((stay) => {
          const passenger = route.passengerRoutes!.find((candidate) =>
            candidate.legs.some((leg) => `${stay}`.endsWith(islandName(leg.destination))));
          const last = passenger?.legs.at(-1);
          if (last && stay.includes(islandName(last.destination))) displayedStayIslands.add(last.destination);
        });
        const stays = uniqueStays.length > 0
          ? uniqueStays.join(' · ')
          : '';
        const dayRoutes = [...new Set(dayEntries.map((entry) => `${entry.leg.origin}|${entry.leg.destination}`))];
        const dayRouteLabel = dayRoutes.length > 1
          ? labels.multiple
          : dayOrigin && dayDestination
            ? `${islandName(dayOrigin)} → ${islandName(dayDestination)}`
            : '';
        return <Fragment key={date}>
          <section className="timeline-day">
            <div className="timeline-day-heading">
              <h3>{shortDate(`${date}T00:00:00`)}</h3>
              <span>{dayRouteLabel}</span>
            </div>
            <ol>
              {dayEntries.map(({ passengerIds, leg }) => {
              const waits = [...new Map(passengerIds.flatMap((id) => {
                const legs = route.passengerRoutes!.find((passenger) => passenger.passengerId === id)?.legs ?? [];
                const previous = legs[legs.findIndex((item) => item.id === leg.id) - 1];
                if (!previous || leg.departure.slice(0, 10) > previous.arrival.slice(0, 10)) return [];
                const minutes = minutesBetween(previous.arrival, leg.departure);
                const transfer = previous.arrivalTerminal !== leg.departureTerminal
                  ? ` · ${t('transferTo')} ${displayTerminal(leg.departureTerminal)}` : '';
                const text = `${t('waitIn')} ${islandName(leg.origin)}: ${duration(minutes)}${transfer}`;
                return [[text, { text, long: minutes >= LONG_WAIT_MINUTES }] as const];
              })).values()];
              return <li className={`timeline-event ${leg.mode === 'FERRY' ? 'ferry-event' : 'flight-event'}`} key={`${passengerIds.join('-')}-${leg.id}`}>
              <time dateTime={leg.departure}>{leg.departure.slice(11, 16)}</time>
              <span className="transport-icon" aria-label={leg.mode === 'FERRY' ? labels.ferry : labels.flight}>{leg.mode === 'FERRY' ? '⛴' : '✈'}</span>
              <div className="timeline-event-content">
                <div><strong>{breakable(passengerIds.length > 1 ? `${passengerIds.slice(0, -1).map((id) => displayPassengerLabel(id)).join(', ')}${passengerConjunction}${displayPassengerLabel(passengerIds.at(-1)!)}` : displayPassengerLabel(passengerIds[0]))}</strong></div>
                <div>{displayTerminal(leg.departureTerminal)} → {displayTerminal(leg.arrivalTerminal)}</div>
                <small>{leg.operator} · {labels.arrival} {leg.arrival.slice(11, 16)}</small>
                {waits.map((wait) => <small key={wait.text} className={wait.long ? 'connection-wait long-wait' : 'connection-wait'}>{wait.text}</small>)}
              </div>
              </li>;
              })}
            </ol>
          </section>
          {stays && <div className="timeline-stay"><strong>{stays}</strong></div>}
        </Fragment>;
      })}
    </section>;
  };
  return (
    <details className={index === 0 ? 'route featured-route' : 'route'} open={index === 0}>
      <summary>
        <span className="route-title">
          <strong className="route-islands">{routeSummary}</strong>
          <span className="route-transport">{fromSaved ? routeHighlight(route, language) : `${labels.option} ${index + 1} · ${routeHighlight(route, language)}`}</span>
          {route.passengerRoutes && route.passengerRoutes.length > 0 && <span className="route-passengers">{labels.passengers} {breakable(passengerNames)}</span>}
          <span>{shortDate(firstDeparture)}, {firstDeparture.slice(11, 16)} {t('until')} {shortDate(lastArrival)}, {lastArrival.slice(11, 16)}</span>
        </span>
        {!fromSaved && index === 0 && <span className="recommended-badge">{labels.recommended}</span>}
      </summary>
      {coordinated ? renderTimeline() : renderLegs(route.legs)}
      {stayWarning && <p className="stay-adjustment" role="status">{stayWarning}</p>}
      <div className="route-footer">
        <p className="route-score">
          {t('totalDuration')}: {tripDuration(minutesBetween(firstDeparture, lastArrival), t('dayShort'), t('daysShort'))} · {labels.score} {route.score}
          {route.nonPreferredLegs > 0 && ` · ${route.nonPreferredLegs} ${route.nonPreferredLegs === 1 ? t('leg') : t('legs')} ${t('otherMode')}`}
          {typeof route.estimatedEmissionsKg === 'number' && ` · ${route.estimatedEmissionsKg.toFixed(2)} kg CO₂e ${labels.estimated}`}
        </p>
        <details className="emissions-breakdown"><summary>{labels.breakdown}</summary><ul>{displayEmissionLegs(route).map(({ leg, passengers: passengerCount }) => <li key={`${leg.id}-${leg.departure}`}>{islandName(leg.origin)} → {islandName(leg.destination)} · {leg.mode === 'FLIGHT' ? labels.flight : labels.ferry} · {estimatedLegEmissions(leg).toFixed(2)} × {passengerCount} {passengerWord(passengerCount)} = {(estimatedLegEmissions(leg) * passengerCount).toFixed(2)} kg CO₂e {labels.estimated}</li>)}</ul><small>{t('emissionsNote')}</small></details>
        {!fromSaved && <>{allowSharing && <label className="share-choice"><input type="checkbox" checked={shared} onChange={(event) => setShared(event.target.checked)} /> {labels.share}</label>}
        <button className="secondary" type="button" onClick={() => onSave(route, shared)}>{labels.save}</button></>}
      </div>
    </details>
  );
}

export function Results({ result, busy, islandName, draft, fromSaved, signedIn = true, onSave }: {
  result: PlanResult | null;
  busy: boolean;
  islandName: (id: string) => string;
  draft: PlanRequest;
  fromSaved?: boolean;
  signedIn?: boolean;
  onSave: (route: Alternative, shared: boolean) => void;
}) {
  const { language, t } = useI18n();
  const labels = resultLabels[language];
  const count = result?.alternatives.length ?? 0;
  const selectedVisits = draft.visits.filter((visit) => visit.island);
  const allowSharing = (draft.passengerConstraints?.length ?? 0) > 1;
  const validAlternatives = [...(result?.alternatives ?? [])].sort((a, b) =>
    a.score - b.score || a.transportMinutes - b.transportMinutes);
  const showSavedHeading = !fromSaved;
  return (
    <section className="panel results" id="resultados" aria-labelledby={showSavedHeading ? 'results-title' : undefined} aria-busy={busy}>
      {showSavedHeading && <h2 id="results-title" tabIndex={-1}>{({ es: 'Alternativas de viaje', ca: 'Alternatives de viatge', en: 'Travel alternatives', de: 'Reisealternativen', fr: 'Alternatives de voyage' } as Record<string,string>)[language]}</h2>}
      <div role="status" className="result-status">
        {busy && <p>{({ es: 'Buscando trayectos compatibles…', ca: 'Cercant trajectes compatibles…', en: 'Searching compatible routes…', de: 'Kompatible Verbindungen werden gesucht…', fr: 'Recherche de trajets compatibles…' } as Record<string,string>)[language]}</p>}
        {!busy && !result && <p>Calcula el itinerario para ver las rutas disponibles y comparar sus horarios.</p>}
        {result?.status === 'NO_SOLUTION' && <p>{resultLabels[language].noSolution}</p>}
        {result?.status === 'CATALOG_UNAVAILABLE' &&
          <p>{t('catalogMissing')}</p>}
        {result?.status === 'TIME_LIMIT' && <p>{t('timeLimit')}</p>}
        {result?.status === 'SOLUTION_FOUND' && count === 0 && <p>{t('noAlternative')}</p>}
        {!fromSaved && count > 0 && <p>{count === 1 ? labels.foundOne : `${count} ${labels.foundMany}`} · {labels.localTime}</p>}
        {!fromSaved && validAlternatives.some((route) => (route.passengerRoutes?.flatMap((passenger) => passenger.legs) ?? route.legs).some((leg) => leg.mode === 'FLIGHT'))
          && <p className="timetable-notice">{t('timetableNotice')}</p>}
      </div>
      {!result && !busy && (
        <section className="trip-summary" aria-labelledby="trip-summary-title">
          <h3 id="trip-summary-title">Resumen del viaje</h3>
          <dl>
            <div><dt>Salida</dt><dd>{draft.origin ? islandName(draft.origin) : 'Por elegir'}</dd></div>
            <div><dt>Llegada</dt><dd>{draft.destination ? islandName(draft.destination) : 'Por elegir'}</dd></div>
            {draft.startDate && draft.endDate &&
              <div><dt>Fechas</dt><dd>{shortDate(draft.startDate)} al {shortDate(draft.endDate)}</dd></div>}
            {selectedVisits.length > 0 && <div><dt>Estancias</dt><dd>
              {selectedVisits.map((visit) => `${islandName(visit.island)} · ${visit.nights || '–'} ${visit.nights === 1 ? 'noche' : 'noches'}`).join(', ')}
            </dd></div>}
          </dl>
        </section>
      )}
        {validAlternatives.map((route, index) => (
      <Route key={`${route.legs[0]?.id ?? 'route'}-${index}`} route={route} index={index} islandName={islandName} commonRoute={routeIslands(route, { ...draft, visits: selectedVisits })} origin={draft.origin} startDate={draft.startDate} endDate={draft.endDate} visits={draft.visits} passengers={draft.passengerConstraints ?? []} onSave={onSave} fromSaved={fromSaved} allowSharing={allowSharing} signedIn={signedIn} />
      ))}
      {!fromSaved && <details className="method">
        <summary>{labels.methodTitle}</summary>
        <p>{t('methodBody')}</p>
      </details>}
    </section>
  );
}

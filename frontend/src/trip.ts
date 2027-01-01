import type { Alternative, PlanRequest } from './api';

/** Islas del viaje en el orden en que las recorre esta alternativa. */
export function routeIslands(route: Alternative | null | undefined, draft: Pick<PlanRequest, 'origin' | 'destination' | 'visits'>) {
  const legs = [...(route?.passengerRoutes?.[0]?.legs ?? route?.legs ?? [])]
    .sort((a, b) => a.departure.localeCompare(b.departure));
  const position = (island: string) => {
    if (island === draft.origin) return -1;
    // Una isla puede aparecer antes como simple escala: cuenta la llegada en la
    // que se hace noche.
    const stay = legs.findIndex((leg, index) => leg.destination === island
      && (!legs[index + 1] || legs[index + 1].departure.slice(0, 10) > leg.arrival.slice(0, 10)));
    const arrival = stay >= 0 ? stay : legs.findIndex((leg) => leg.destination === island);
    return arrival >= 0 ? arrival : legs.length;
  };
  const visits = (draft.visits ?? []).map((visit) => visit.island).filter(Boolean)
    .map((island, index) => ({ island, index, at: position(island) }))
    .sort((a, b) => a.at - b.at || a.index - b.index)
    .map(({ island }) => island);
  return [...new Set([draft.origin, ...visits, ...(draft.destination ? [draft.destination] : [])])];
}

/** Noches escritas a mano: ignora los decimales y nunca baja de una. */
export function parseNights(text: string) {
  return Math.max(1, Number(/^\d+/.exec(text)?.[0] ?? 1));
}

/** Nombre visible de un pasajero a partir de su identificador interno. */
export function passengerName(id: string | null | undefined, passengers: NonNullable<PlanRequest['passengerConstraints']>) {
  const known = id ? passengers.find((passenger) => passenger.id === id) : undefined;
  if (known?.alias) return known.alias;
  if (!id) return '';
  return id.split('::')[0];
}

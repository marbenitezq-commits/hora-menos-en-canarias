import { describe, expect, it } from 'vitest';
import type { Alternative, Service } from './api';
import { parseNights, passengerName, routeIslands } from './trip';

function leg(origin: string, destination: string, departure: string, arrival: string): Service {
  return { id: `${origin}-${destination}`, origin, destination, departure, arrival,
    departureTerminal: origin, arrivalTerminal: destination, mode: 'FERRY', operator: 'Prueba' };
}
function route(legs: Service[]): Alternative {
  return { legs, transportMinutes: 0, score: 0, nonPreferredLegs: 0 };
}

describe('datos del viaje', () => {
  it('ordena las islas según los trayectos y no según se marcaron', () => {
    const draft = { origin: 'TENERIFE', destination: 'TENERIFE',
      visits: [{ island: 'LA_GOMERA', nights: 1 }, { island: 'LANZAROTE', nights: 1 }] };
    expect(routeIslands(route([
      leg('TENERIFE', 'LANZAROTE', '2027-02-01T08:00', '2027-02-01T09:00'),
      leg('LANZAROTE', 'LA_GOMERA', '2027-02-02T08:00', '2027-02-02T12:00'),
      leg('LA_GOMERA', 'TENERIFE', '2027-02-03T08:00', '2027-02-03T09:00'),
    ]), draft)).toEqual(['TENERIFE', 'LANZAROTE', 'LA_GOMERA']);
  });

  it('no confunde una escala con la estancia', () => {
    const draft = { origin: 'LANZAROTE', destination: 'LANZAROTE',
      visits: [{ island: 'GRAN_CANARIA', nights: 1 }, { island: 'EL_HIERRO', nights: 1 }] };
    expect(routeIslands(route([
      leg('LANZAROTE', 'GRAN_CANARIA', '2027-02-01T08:00', '2027-02-01T09:00'),
      leg('GRAN_CANARIA', 'EL_HIERRO', '2027-02-01T11:00', '2027-02-01T12:00'),
      leg('EL_HIERRO', 'GRAN_CANARIA', '2027-02-02T08:00', '2027-02-02T09:00'),
      leg('GRAN_CANARIA', 'LANZAROTE', '2027-02-03T08:00', '2027-02-03T09:00'),
    ]), draft)).toEqual(['LANZAROTE', 'EL_HIERRO', 'GRAN_CANARIA']);
  });

  it('interpreta las noches escritas', () => {
    expect(['3', '2.5', '2,5', '', '0', '12'].map(parseNights)).toEqual([3, 2, 2, 1, 1, 12]);
  });

  it('conserva los nombres que acaban en número', () => {
    const passengers = [{ id: 'Ana-1::1', alias: 'Ana-1', allowedModes: [] }, { id: 'Luis (2)::2', alias: 'Luis (2)', allowedModes: [] }];
    expect(passengerName('Ana-1::1', passengers)).toBe('Ana-1');
    expect(passengerName('Luis (2)::2', [])).toBe('Luis (2)');
    expect(passengerName(null, passengers)).toBe('');
  });
});

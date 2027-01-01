import { afterEach, describe, expect, it, vi } from 'vitest';
import { calculatePlan, getCatalog, getWeather, login, googleLogin, getPrivateTrips, savePrivateTrip, type PlanRequest } from './api';

const request: PlanRequest = {
  startDate: '2026-12-10', endDate: '2026-12-12', origin: 'TENERIFE', destination: 'TENERIFE',
  visits: [{ island: 'EL_HIERRO', nights: 1 }], allowedModes: ['FERRY', 'FLIGHT'], preferredMode: null,
};

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe('cliente de la API', () => {
  it('recupera el catálogo y conserva sus metadatos', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({
      islands: [{ id: 'TENERIFE', name: 'Tenerife' }], validFrom: '2026-12-10', validUntil: '2027-05-30',
      timeZone: 'Atlantic/Canary', source: 'test-services.csv',
    }), { status: 200, headers: { 'Content-Type': 'application/json' } })));
    const catalog = await getCatalog(new AbortController().signal);
    expect(catalog.timeZone).toBe('Atlantic/Canary');
    expect(catalog.source).toBe('test-services.csv');
    expect(fetch).toHaveBeenCalledWith('/api/planning/catalog', expect.objectContaining({ signal: expect.any(AbortSignal) }));
  });

  it('envía el plan como JSON y devuelve la alternativa calculada', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({
      status: 'SOLUTION_FOUND', alternatives: [{ legs: [], transportMinutes: 90, score: 10, nonPreferredLegs: 0 }],
    }), { status: 200, headers: { 'Content-Type': 'application/json' } })));
    const result = await calculatePlan(request);
    const options = vi.mocked(fetch).mock.calls[0][1] as RequestInit;
    expect(result.status).toBe('SOLUTION_FOUND');
    expect(options.method).toBe('POST');
    expect(JSON.parse(String(options.body))).toEqual(request);
  });

  it('no duplica una búsqueda que supera el tiempo máximo del cliente', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('fetch', vi.fn((_url: string, options?: RequestInit) => new Promise<Response>((_, reject) => {
      options?.signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')), { once: true });
    })));

    const pending = calculatePlan(request);
    const rejection = pending.catch((error: unknown) => error);
    await vi.advanceTimersByTimeAsync(60_001);

    await expect(rejection).resolves.toMatchObject({ message: expect.stringContaining('El cálculo está tardando demasiado') });
    expect(fetch).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
  });

  it('reintenta una respuesta temporal del catálogo', async () => {
    vi.stubGlobal('fetch', vi.fn()
      .mockResolvedValueOnce(new Response('{}', { status: 503 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({
        islands: [], validFrom: null, validUntil: null,
        timeZone: 'Atlantic/Canary', source: 'test',
      }), { status: 200 })));

    await expect(getCatalog(new AbortController().signal)).resolves.toMatchObject({ source: 'test' });
    expect(fetch).toHaveBeenCalledTimes(2);
  });

  it('no reintenta automáticamente un fallo de red del cálculo', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('network')));

    await expect(calculatePlan(request)).rejects.toThrow('No se ha podido conectar');
    expect(fetch).toHaveBeenCalledTimes(1);
  });

  it('devuelve el mensaje del backend cuando la petición es inválida', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ message: 'Las fechas no son válidas', field: 'startDate' }), { status: 400 })));
    await expect(calculatePlan(request)).rejects.toMatchObject({ message: 'Las fechas no son válidas', field: 'startDate' });
  });

  it('codifica los parámetros de la previsión meteorológica', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ island: 'LA_GOMERA', date: '2026-12-10' }), { status: 200 })));
    await getWeather('LA GOMERA', '2026-12-10');
    expect(fetch).toHaveBeenCalledWith('/api/weather?island=LA+GOMERA&date=2026-12-10', expect.anything());
  });

  it('envía las credenciales al iniciar sesión', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ token: 'token-test', email: 'mar@example.com' }), { status: 200 })));
    await expect(login('mar@example.com', 'secret')).resolves.toMatchObject({ token: 'token-test' });
    expect(JSON.parse(String(vi.mocked(fetch).mock.calls[0][1]?.body))).toEqual({ email: 'mar@example.com', password: 'secret' });
  });

  it('envía el token al consultar los viajes privados', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('[]', { status: 200 })));
    await expect(getPrivateTrips('token-test')).resolves.toEqual([]);
    expect(vi.mocked(fetch).mock.calls[0][1]?.headers).toEqual({ Authorization: 'Bearer token-test' });
  });

  it('guarda el nombre y la ruta seleccionada en un viaje', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ id: 'trip-1' }), { status: 200 })));
    const route = { legs: [], transportMinutes: 0, score: 1, nonPreferredLegs: 0 };
    await savePrivateTrip('token-test', request, route, true, 'Viaje de prueba');
    const options = vi.mocked(fetch).mock.calls[0][1] as RequestInit;
    expect(options.method).toBe('POST');
    expect(JSON.parse(String(options.body))).toMatchObject({ name: 'Viaje de prueba', shared: true, request, route });
  });

  it('envía la credencial de Google al endpoint correspondiente', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify({ token: 'google-token' }), { status: 200 })));
    await googleLogin('id-token-test');
    expect(fetch).toHaveBeenCalledWith('/api/auth/google', expect.objectContaining({ method: 'POST' }));
    expect(JSON.parse(String(vi.mocked(fetch).mock.calls[0][1]?.body))).toEqual({ idToken: 'id-token-test' });
  });
});

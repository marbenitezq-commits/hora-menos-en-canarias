export type Mode = 'FERRY' | 'FLIGHT';
export type Visit = { island: string; nights: number };

export type PlanRequest = {
  startDate: string;
  endDate: string;
  origin: string;
  destination: string;
  visits: Visit[];
  allowedModes: Mode[];
  preferredMode: Mode | null;
  passengerConstraints?: { id: string; alias?: string; email?: string; allowedModes: Mode[]; vehicleRequired?: boolean; maxConnections?: number | null; maxArrivalDifferenceMinutes?: number | null; preferredMode?: Mode | null; stayToleranceNights?: number | null }[];
  routeStale?: boolean;
};

export type Catalog = {
  islands: { id: string; name: string }[];
  validFrom: string | null;
  validUntil: string | null;
  timeZone: string;
  source: string | null;
  obtainedAt?: string | null;
};

export type Service = {
  id: string;
  origin: string;
  destination: string;
  departureTerminal: string;
  arrivalTerminal: string;
  mode: Mode;
  departure: string;
  arrival: string;
  operator: string;
  source?: string | null;
};

export type Alternative = {
  legs: Service[];
  transportMinutes: number;
  score: number;
  nonPreferredLegs: number;
  passengerRoutes?: { passengerId: string; legs: Service[] }[];
  arrivalSpreadMinutes?: number;
  estimatedEmissionsKg?: number;
  emissionsBasis?: string;
};

export type PlanResult = {
  status: 'SOLUTION_FOUND' | 'NO_SOLUTION' | 'TIME_LIMIT' | 'CATALOG_UNAVAILABLE';
  alternatives: Alternative[];
};

export type WeatherForecast = {
  island: string;
  islandName: string;
  date: string;
  temperatureMax: number | null;
  temperatureMin: number | null;
  weatherCode: number | null;
  precipitationProbability: number | null;
  windSpeedMax: number | null;
  source: string;
};

export type AuthUser = { token: string | null; email: string; fullName?: string; phone?: string };
export type RegistrationResult = { message: string };
export type PrivateTrip = { id: string; owner: string; name: string; shared: boolean; request: PlanRequest; route: Alternative | null };
export type TripInvitation = { tripId: string; tripName: string; participantId: string; alias: string };

export class PlanningError extends Error {
  constructor(message: string, readonly field?: keyof PlanRequest, readonly status?: number) {
    super(message);
  }
}

function apiUrl(path: string) {
  // La interfaz y la API comparten origen, así que basta con la ruta.
  return path;
}

async function request<T>(url: string, options?: RequestInit, retries = 0): Promise<T> {
  for (let attempt = 0; ; attempt++) {
    const timeoutController = new AbortController();
    let timedOut = false;
    const timeoutId = setTimeout(() => {
      timedOut = true;
      timeoutController.abort();
    }, 60_000);
    const externalSignal = options?.signal;
    const abortFromCaller = () => timeoutController.abort();
    externalSignal?.addEventListener('abort', abortFromCaller, { once: true });
    try {
      const response = await fetch(apiUrl(url), { ...options, signal: timeoutController.signal });
      if (!response.ok) {
        const error = await response.json().catch(() => null);
        if (attempt < retries && [502, 503, 504].includes(response.status)) {
          await new Promise((resolve) => setTimeout(resolve, 500 * (attempt + 1)));
          continue;
        }
        throw new PlanningError(error?.message ?? 'El planificador no está disponible en este momento.', error?.field, response.status);
      }
      if (response.status === 204) return undefined as T;
      const body = await response.text();
      return (body ? JSON.parse(body) : undefined) as T;
    } catch (error) {
      if (error instanceof PlanningError) throw error;
      if (externalSignal?.aborted) throw new Error('La petición fue cancelada.');
      // A calculation that reached the client timeout must not be sent again:
      // the original request may still be finishing on the server and a retry
      // would duplicate the expensive search. Leave the user an actionable
      // message instead of creating a second concurrent calculation.
      if (timedOut) throw new Error('El cálculo está tardando demasiado. Prueba con menos islas o menos días de margen.');
      if (attempt < retries) {
        await new Promise((resolve) => setTimeout(resolve, 500 * (attempt + 1)));
        continue;
      }
      throw new Error('No se ha podido conectar con el planificador. Vuelve a intentarlo.');
    } finally {
      clearTimeout(timeoutId);
      externalSignal?.removeEventListener('abort', abortFromCaller);
    }
  }
}

export function getCatalog(signal: AbortSignal) {
  return request<Catalog>('/api/planning/catalog', { signal }, 2);
}

export function calculatePlan(plan: PlanRequest) {
  return request<PlanResult>('/api/planning/plan', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(plan),
  }, 0);
}

export function getWeather(island: string, date: string, signal?: AbortSignal) {
  const query = new URLSearchParams({ island, date });
  return request<WeatherForecast>(`/api/weather?${query.toString()}`, { signal });
}

export function login(email: string, password: string) { return request<AuthUser>('/api/auth/login', { method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({email,password}) }); }
export function register(email: string, password: string, fullName: string, phone: string) { return request<RegistrationResult>('/api/auth/register', { method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({email,password,fullName,phone}) }); }
export function googleLogin(idToken: string) { return request<AuthUser>('/api/auth/google', { method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({idToken}) }); }
export function resetPasswordWithGoogle(idToken: string, newPassword: string) { return request<AuthUser>('/api/auth/google/password', { method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({idToken,newPassword}) }); }
export function getCurrentUser(token: string) { return request<AuthUser>('/api/auth/me', { headers:{ Authorization:`Bearer ${token}` } }, 2); }
export function updateProfile(token: string, profile: { fullName: string; phone: string; currentPassword?: string; newPassword?: string }) { return request<AuthUser>('/api/auth/me', { method:'PUT', headers:{'Content-Type':'application/json',Authorization:`Bearer ${token}`}, body:JSON.stringify(profile) }); }
export function getPrivateTrips(token: string) { return request<PrivateTrip[]>('/api/trips', { headers:{ Authorization:`Bearer ${token}` } }, 2); }
export function getInvitations(token: string) { return request<TripInvitation[]>('/api/invitations', { headers:{ Authorization:`Bearer ${token}` } }); }
export function savePrivateTrip(token: string, requestData: PlanRequest, route: Alternative, shared: boolean, name?: string) { return request<PrivateTrip>('/api/trips', { method:'POST', headers:{'Content-Type':'application/json',Authorization:`Bearer ${token}`}, body:JSON.stringify({name: name ?? `Viaje ${requestData.origin} → ${requestData.destination}`,shared,request:requestData,route}) }); }
export function updatePrivateTrip(token: string, id: string, requestData: PlanRequest, route: Alternative, shared: boolean, name: string) { return request<PrivateTrip>(`/api/trips/${id}`, { method:'PUT', headers:{'Content-Type':'application/json',Authorization:`Bearer ${token}`}, body:JSON.stringify({name,shared,request:requestData,route}) }); }
export function planPrivateTrip(token: string, id: string) { return request<PlanResult>(`/api/trips/${id}/plan`, { method:'POST', headers:{ Authorization:`Bearer ${token}` } }); }
export function deletePrivateTrip(token: string, id: string) { return request<void>(`/api/trips/${id}`, { method:'DELETE', headers:{ Authorization:`Bearer ${token}` } }); }
export function acceptInvitation(token: string, participantId: string) { return request<PrivateTrip>(`/api/invitations/${participantId}/accept`, { method:'POST', headers:{ Authorization:`Bearer ${token}` } }); }
export function rejectInvitation(token: string, participantId: string) { return request<void>(`/api/invitations/${participantId}/reject`, { method:'POST', headers:{ Authorization:`Bearer ${token}` } }); }

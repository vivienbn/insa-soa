// Accès à l'API : toutes les requêtes passent par la gateway (même origine que cette page).
// Si un utilisateur est connecté (Keycloak), son jeton JWT est joint à chaque requête.

export const KEYCLOAK_TOKEN_URL = 'http://localhost:8180/realms/ecommerce/protocol/openid-connect/token';
const KEYCLOAK_CLIENT_ID = 'ecommerce-client';
const STORAGE_KEY = 'ecommerce.session';

export class ApiError extends Error {
    constructor(status, message) {
        super(message);
        this.status = status;
    }
}

let session = JSON.parse(sessionStorage.getItem(STORAGE_KEY) || 'null');
if (session && session.expiresAt < Date.now()) {
    session = null;
    sessionStorage.removeItem(STORAGE_KEY);
}

export function getSession() {
    return session;
}

export async function api(method, path, body) {
    const headers = { Accept: 'application/json' };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (session) headers.Authorization = `Bearer ${session.token}`;

    let response;
    try {
        response = await fetch(path, {
            method,
            headers,
            body: body === undefined ? undefined : JSON.stringify(body),
        });
    } catch (e) {
        throw new ApiError(0, "La gateway ne répond pas (http://localhost:8080). Est-elle démarrée ?");
    }

    const text = await response.text();
    let data = null;
    if (text) {
        try { data = JSON.parse(text); } catch { data = text; }
    }
    if (!response.ok) {
        throw new ApiError(response.status, describeError(response.status, data));
    }
    return data;
}

function describeError(status, data) {
    if (status === 401) return 'Authentification requise : connectez-vous (sécurité Keycloak active).';
    if (status === 403) return 'Droits insuffisants : cette action est réservée au rôle admin.';
    if (status === 503 && !(data && data.detail)) return 'Service momentanément indisponible (503). Est-il enregistré dans Eureka ?';
    if (data && typeof data === 'object' && data.detail) return data.detail;
    if (data && typeof data === 'object' && data.error) return `${data.error} (${status})`;
    return `Erreur HTTP ${status}`;
}

/** Connexion « mot de passe » auprès de Keycloak (client public ecommerce-client). */
export async function login(username, password) {
    let response;
    try {
        response = await fetch(KEYCLOAK_TOKEN_URL, {
            method: 'POST',
            headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
            body: new URLSearchParams({ grant_type: 'password', client_id: KEYCLOAK_CLIENT_ID, username, password }),
        });
    } catch (e) {
        throw new ApiError(0, 'Keycloak ne répond pas (http://localhost:8180) : lancez « docker compose up -d keycloak ».');
    }
    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
        throw new ApiError(response.status, data.error_description || 'Identifiants invalides');
    }
    const claims = decodeJwt(data.access_token);
    session = {
        token: data.access_token,
        username: claims.preferred_username || username,
        roles: (claims.realm_access && claims.realm_access.roles || []).filter(r => r === 'admin' || r === 'user'),
        expiresAt: Date.now() + (data.expires_in || 300) * 1000,
    };
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    return session;
}

export function logout() {
    session = null;
    sessionStorage.removeItem(STORAGE_KEY);
}

function decodeJwt(token) {
    const payload = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
    const json = decodeURIComponent(atob(payload).split('')
        .map(c => '%' + c.charCodeAt(0).toString(16).padStart(2, '0')).join(''));
    return JSON.parse(json);
}

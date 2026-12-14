// Accès à l'API : toutes les requêtes passent par la gateway (même origine que cette page).

export class ApiError extends Error {
    constructor(status, message) {
        super(message);
        this.status = status;
    }
}

export async function api(method, path, body) {
    const headers = { Accept: 'application/json' };
    if (body !== undefined) headers['Content-Type'] = 'application/json';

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
    if (status === 503 && !(data && data.detail)) return 'Service momentanément indisponible (503). Est-il enregistré dans Eureka ?';
    if (data && typeof data === 'object' && data.detail) return data.detail;
    if (data && typeof data === 'object' && data.error) return `${data.error} (${status})`;
    return `Erreur HTTP ${status}`;
}

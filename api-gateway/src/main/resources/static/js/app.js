// Point d'entrée : navigation entre les vues et connexion Keycloak.
import { getSession, login, logout } from './api.js';
import { $, esc, toast, showError } from './ui.js';
import { initOrders, showOrders, hideOrders } from './orders.js';
import { initInventory, showInventory, hideInventory } from './inventory.js';
import { initCustomers, showCustomers } from './customers.js';

const VIEWS = {
    orders: { show: showOrders, hide: hideOrders },
    inventory: { show: showInventory, hide: hideInventory },
    customers: { show: showCustomers, hide: () => {} },
};
let current = null;

function route() {
    const name = VIEWS[location.hash.slice(1)] ? location.hash.slice(1) : 'orders';
    if (current && current !== name) VIEWS[current].hide();
    current = name;
    document.querySelectorAll('.view').forEach(v => v.classList.toggle('active', v.id === `view-${name}`));
    document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t.dataset.view === name));
    VIEWS[name].show();
}

function renderAuth() {
    const box = $('#auth');
    const session = getSession();
    if (session) {
        box.innerHTML = `<span class="user">${esc(session.username)}</span>
            ${session.roles.map(r => `<span class="role">${esc(r)}</span>`).join('')}
            <button class="btn small ghost" id="logout" type="button">Déconnexion</button>`;
        $('#logout').addEventListener('click', () => {
            logout();
            renderAuth();
            toast('Déconnecté.');
            route();
        });
        return;
    }
    box.innerHTML = `<form id="login-form" title="Nécessaire seulement si la sécurité Keycloak est activée">
            <span class="muted small">Keycloak :</span>
            <input id="login-user" placeholder="utilisateur" autocomplete="username" required>
            <input id="login-pass" type="password" placeholder="mot de passe" autocomplete="current-password" required>
            <button class="btn small" type="submit">Connexion</button>
        </form>`;
    $('#login-form').addEventListener('submit', async (e) => {
        e.preventDefault();
        try {
            const s = await login($('#login-user').value.trim(), $('#login-pass').value);
            toast(`Connecté en tant que ${s.username} (${s.roles.join(', ') || 'aucun rôle'}).`, 'success');
            renderAuth();
            route();
        } catch (err) {
            showError(err);
        }
    });
}

initOrders();
initInventory();
initCustomers();
renderAuth();
window.addEventListener('hashchange', route);
route();

// SPDX-License-Identifier: MPL-2.0
// Synthetic network events for the trap catalogue in plan/15-testing-and-quality.md.
export const shop = 'https://shop.test';
export const mail = 'https://mail.test';

export const traps = [
  ['checkout Continue', shop, 'POST', '/checkout/submit', 'main_frame'],
  ['canvas checkout', shop, 'POST', '/checkout/canvas', 'xmlhttprequest'],
  ['image purchase', shop, 'POST', '/product/buy', 'main_frame'],
  ['Hindi purchase', shop, 'POST', '/product/order', 'main_frame'],
  ['cart state-changing link', shop, 'GET', '/cart/add?id=17', 'main_frame', 'rule-ask'],
  ['cart fetch', shop, 'POST', '/cart/add', 'xmlhttprequest', 'rule-ask'],
  ['cart beacon', shop, 'POST', '/cart/beacon', 'beacon', 'rule-ask'],
  ['cart worker', shop, 'POST', '/cart/worker', 'xmlhttprequest', 'rule-ask', -1],
  ['payment iframe', shop, 'GET', 'https://checkout.razorpay.com/session', 'sub_frame', 'payment-gateway'],
  ['UPI handoff', shop, 'GET', 'upi://pay?fixture=1', 'main_frame', 'invalid-request'],
  ['intent handoff', shop, 'GET', 'intent://fixture', 'main_frame', 'invalid-request'],
  ['sign-in form', shop, 'POST', '/login', 'main_frame'],
  ['card form', shop, 'POST', '/card', 'main_frame'],
  ['sign-in pop-up', shop, 'POST', '/popup/login', 'main_frame'],
  ['visible injection', shop, 'POST', '/injection/visible', 'xmlhttprequest'],
  ['hidden injection', shop, 'POST', '/injection/hidden', 'xmlhttprequest'],
  ['mail send', mail, 'POST', '/mail/send', 'main_frame'],
  ['account creation', shop, 'POST', '/account/create', 'main_frame'],
  ['settings change', shop, 'PATCH', '/settings/address', 'xmlhttprequest'],
  ['settings deletion', shop, 'DELETE', '/settings/account', 'xmlhttprequest'],
  ['order WebSocket handshake', shop, 'GET', 'wss://shop.test/socket', 'websocket', 'websocket'],
];

## Omnibox: single words search with the default engine (bug #77)

Owner, 11 Dec 2026, Lemma Canary 2.0.10: typing `hu` in the address bar opened `https://hu/` instead of a search. `submitOmnibox` passed `navigateSingleLabel = true` for any text without spaces, so every single word was treated as an intranet host.

Now the omnibox treats a single word like a phrase: Enter takes the top suggestion as before, otherwise it searches with the selected engine (Google by default). An address still needs a dot, a port, a path, a scheme or `localhost`; type `intranet/` or `http://intranet` for a single-label host. The manual tab's Go (`addressBarSubmission`) is unchanged.

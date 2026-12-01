# sneaker_backend

Local PostgreSQL can use `DATABASE_URL_LOCAL` with Spring's datasource username and password environment variables. Render uses `DATABASE_URL`. Set `SNEAKERSHOP_LOCAL_DEMO=true` only for local development that needs demo password resets or legacy management routes.

## Stripe sandbox checkout

Set `STRIPE_SECRET_KEY` to the sandbox API key and `STRIPE_WEBHOOK_SECRET` to the signing secret for the webhook destination. Set `STRIPE_CHECKOUT_FRONTEND_URL` to the storefront origin when it differs from `http://localhost:3000`. Spring applies the checkout migration when it starts against the existing PostgreSQL schema.

For checkout on the storefront, also set `STRIPE_PUBLISHABLE_KEY` to the `pk_test_` key from the same Stripe sandbox. The storefront requests `uiMode: "elements"` and uses the returned client secret to load Stripe Elements.

For local testing, use the Stripe CLI and set `STRIPE_WEBHOOK_SECRET` to the signing secret it prints before starting Spring.

```sh
stripe listen --events checkout.session.completed,checkout.session.async_payment_succeeded,checkout.session.async_payment_failed,checkout.session.expired \
  --forward-to localhost:8080/api/v1/checkout/webhook
```

On Render, configure the same four events on a Stripe sandbox webhook destination at `https://<backend-host>/api/v1/checkout/webhook` and use that destination's signing secret. Checkout prices are in EUR and Stripe collects an Austrian shipping address.

## Order confirmation email

Set `RESEND_API_KEY` to a Resend sending key and `CHECKOUT_CONFIRMATION_TEST_RECIPIENT` to your Resend account email. Enter that same email address in Stripe Checkout. The default sender is `SneakerShop <onboarding@resend.dev>`. When using a verified sending domain, set `CHECKOUT_CONFIRMATION_FROM` to an address on that domain.

Spring queues one confirmation for a verified paid order if the Stripe Checkout email matches the configured test recipient. Mail delivery runs separately from payment processing and retries with a stable Resend idempotency key.

## Google sign-in

Set `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` in the backend environment. Register the backend URL ending in `/login/oauth2/code/google` as an authorized redirect URI in Google Cloud. Spring uses Render's public service URL by default, and `GOOGLE_REDIRECT_URI` can override the full callback URL. Use the same storefront origin as Checkout for sign-in redirects.

The first verified Google sign-in creates a SneakerShop account. If the email is already registered with a password, the shopper signs in with that password.

## Order fulfillment

Set `ORDER_ADMIN_GOOGLE_EMAIL` on the backend to the Google account authorized to manage the storefront. An empty value denies access. The Orders panel loads a paid order’s delivery address from its Stripe Checkout Session on demand and records test shipments in PostgreSQL.

The **Create product** page at `/admin/products/new` publishes a product with its photos and selected catalogs. It accepts one to five JPEG or PNG photos up to 5 MB and 16 megapixels each. S3 credentials need permission to upload photos under `products/` and delete unused uploads if a publication fails.

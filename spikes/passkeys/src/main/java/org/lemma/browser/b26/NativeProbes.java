// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b26;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.credentials.CreateCredentialException;
import android.credentials.CreateCredentialRequest;
import android.credentials.CreateCredentialResponse;
import android.credentials.CredentialManager;
import android.credentials.CredentialOption;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialRequest;
import android.credentials.GetCredentialResponse;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;
import android.util.Base64;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.fido.Fido;
import com.google.android.gms.fido.common.Transport;
import com.google.android.gms.fido.fido2.Fido2PrivilegedApiClient;
import com.google.android.gms.fido.fido2.api.common.Attachment;
import com.google.android.gms.fido.fido2.api.common.AttestationConveyancePreference;
import com.google.android.gms.fido.fido2.api.common.AuthenticatorErrorResponse;
import com.google.android.gms.fido.fido2.api.common.AuthenticatorSelectionCriteria;
import com.google.android.gms.fido.fido2.api.common.BrowserPublicKeyCredentialCreationOptions;
import com.google.android.gms.fido.fido2.api.common.BrowserPublicKeyCredentialRequestOptions;
import com.google.android.gms.fido.fido2.api.common.PublicKeyCredential;
import com.google.android.gms.fido.fido2.api.common.PublicKeyCredentialCreationOptions;
import com.google.android.gms.fido.fido2.api.common.PublicKeyCredentialDescriptor;
import com.google.android.gms.fido.fido2.api.common.PublicKeyCredentialParameters;
import com.google.android.gms.fido.fido2.api.common.PublicKeyCredentialRequestOptions;
import com.google.android.gms.fido.fido2.api.common.PublicKeyCredentialRpEntity;
import com.google.android.gms.fido.fido2.api.common.PublicKeyCredentialUserEntity;
import com.google.android.gms.fido.fido2.api.common.ResidentKeyRequirement;
import com.google.android.gms.tasks.Task;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/** Direct controls for the same provider APIs, with a fixed origin and the same fixture RP as Gecko. */
final class NativeProbes implements AutoCloseable {
    private static final String ORIGIN = BuildConfig.FIXTURE_ORIGIN;
    private static final String CM = "androidx.credentials.";
    private static final String PUBLIC_KEY_TYPE = CM + "TYPE_PUBLIC_KEY_CREDENTIAL";
    private static final int BASE64_FLAGS = Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP;

    private final PasskeyActivity activity;
    private final Consumer<String> report;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean closed;
    private String operationLabel;
    private CancellationSignal signal;
    private Request fidoRequest;

    private record Request(String ticket, JSONObject publicKey, String clientData) {
        byte[] clientDataHash() {
            try {
                return MessageDigest.getInstance("SHA-256").digest(clientData.getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    NativeProbes(PasskeyActivity activity, Consumer<String> report) {
        this.activity = activity;
        this.report = report;
    }

    boolean busy() {
        return operationLabel != null;
    }

    void run(String route, String operation) {
        if (closed || busy()) return;
        operationLabel = route + " " + operation;
        report.accept(operationLabel + " started");
        worker.execute(() -> {
            try {
                JSONObject options = post("/options", new JSONObject().put("route", route).put("operation", operation));
                Request request = new Request(options.getString("ticket"), options.getJSONObject("publicKey"),
                        options.getString("clientDataJSON"));
                activity.runOnUiThread(() -> launch(route, operation.equals("create"), request));
            } catch (IOException | JSONException error) {
                activity.runOnUiThread(() -> finish("fixture-request-failed"));
            }
        });
    }

    private void launch(String route, boolean create, Request request) {
        if (closed) return;
        try {
            if (route.equals("credential-manager")) credentialManager(create, request);
            else fido2(create, request);
        } catch (SecurityException error) {
            finish("security-exception");
        } catch (JSONException | IllegalArgumentException error) {
            finish("invalid-options");
        }
    }

    @SuppressLint("MissingPermission") // The probe flavor declares SET_ORIGIN. The stock flavor never calls this.
    private void credentialManager(boolean create, Request request) throws JSONException {
        CredentialManager manager = activity.getSystemService(CredentialManager.class);
        if (manager == null) {
            finish("service-unavailable");
            return;
        }
        Bundle data = new Bundle();
        data.putString(CM + "BUNDLE_KEY_REQUEST_JSON", request.publicKey.toString());
        data.putByteArray(CM + "BUNDLE_KEY_CLIENT_DATA_HASH", request.clientDataHash());
        data.putBoolean(CM + "BUNDLE_KEY_IS_AUTO_SELECT_ALLOWED", false);
        signal = new CancellationSignal();
        if (create) {
            JSONObject user = request.publicKey.getJSONObject("user");
            Bundle display = new Bundle();
            display.putCharSequence(CM + "BUNDLE_KEY_USER_ID", user.getString("id"));
            display.putCharSequence(CM + "BUNDLE_KEY_USER_DISPLAY_NAME", user.getString("displayName"));
            data.putBundle(CM + "BUNDLE_KEY_REQUEST_DISPLAY_INFO", display);
            data.putString(CM + "BUNDLE_KEY_SUBTYPE", CM + "BUNDLE_VALUE_SUBTYPE_CREATE_PUBLIC_KEY_CREDENTIAL_REQUEST");
            CreateCredentialRequest options = new CreateCredentialRequest.Builder(PUBLIC_KEY_TYPE, data, data)
                    .setAlwaysSendAppInfoToProvider(true).setOrigin(ORIGIN).build();
            manager.createCredential(activity, options, signal, activity.getMainExecutor(), new OutcomeReceiver<>() {
                @Override
                public void onResult(CreateCredentialResponse value) {
                    finishCredentialManager(request, value.getData(), "REGISTRATION");
                }

                @Override
                public void onError(CreateCredentialException error) {
                    finish(frameworkError(error.getType()));
                }
            });
        } else {
            data.putString(CM + "BUNDLE_KEY_SUBTYPE", CM + "BUNDLE_VALUE_SUBTYPE_GET_PUBLIC_KEY_CREDENTIAL_OPTION");
            CredentialOption option = new CredentialOption.Builder(PUBLIC_KEY_TYPE, data, data).build();
            GetCredentialRequest options = new GetCredentialRequest.Builder(data).addCredentialOption(option)
                    .setAlwaysSendAppInfoToProvider(true).setOrigin(ORIGIN).build();
            manager.getCredential(activity, options, signal, activity.getMainExecutor(), new OutcomeReceiver<>() {
                @Override
                public void onResult(GetCredentialResponse value) {
                    finishCredentialManager(request, value.getCredential().getData(), "AUTHENTICATION");
                }

                @Override
                public void onError(GetCredentialException error) {
                    finish(frameworkError(error.getType()));
                }
            });
        }
    }

    private static String frameworkError(String type) {
        // Types defined by the platform are stable. Never include a provider message or custom type.
        return switch (type) {
            case CreateCredentialException.TYPE_USER_CANCELED, GetCredentialException.TYPE_USER_CANCELED -> "user-canceled";
            case CreateCredentialException.TYPE_NO_CREATE_OPTIONS -> "no-create-options";
            case GetCredentialException.TYPE_NO_CREDENTIAL -> "no-credential";
            case CreateCredentialException.TYPE_INTERRUPTED, GetCredentialException.TYPE_INTERRUPTED -> "interrupted";
            default -> "provider-error";
        };
    }

    private void finishCredentialManager(Request request, Bundle data, String responseKind) {
        if (closed) return;
        try {
            String json = data.getString(CM + "BUNDLE_KEY_" + responseKind + "_RESPONSE_JSON");
            if (json == null) throw new JSONException("Missing response");
            JSONObject credential = new JSONObject(json);
            JSONObject response = credential.getJSONObject("response");
            // Privileged providers can return placeholder client data when signing our supplied hash.
            // Keep complete client data as returned so app-origin responses fail RP verification.
            String returned = response.optString("clientDataJSON", "");
            if (returned.isEmpty() || new String(decode(returned), StandardCharsets.UTF_8).equals("{}")) {
                response.put("clientDataJSON", Base64.encodeToString(request.clientData.getBytes(StandardCharsets.UTF_8), BASE64_FLAGS));
                report.accept(operationLabel + " provider returned placeholder-client-data");
            }
            verify(request, credential);
        } catch (JSONException | IllegalArgumentException error) {
            finish("invalid-response");
        }
    }

    private void fido2(boolean create, Request request) throws JSONException {
        Fido2PrivilegedApiClient client = Fido.getFido2PrivilegedApiClient(activity);
        JSONObject options = request.publicKey;
        Uri origin = Uri.parse(ORIGIN);
        Task<PendingIntent> task;
        if (create) {
            JSONObject rp = options.getJSONObject("rp");
            JSONObject user = options.getJSONObject("user");
            var selection = new AuthenticatorSelectionCriteria.Builder().setAttachment(Attachment.PLATFORM)
                    .setRequireResidentKey(true).setResidentKeyRequirement(ResidentKeyRequirement.RESIDENT_KEY_REQUIRED).build();
            var parameters = new PublicKeyCredentialCreationOptions.Builder()
                    .setRp(new PublicKeyCredentialRpEntity(rp.getString("id"), rp.getString("name"), ""))
                    .setUser(new PublicKeyCredentialUserEntity(decode(user.getString("id")), user.getString("name"), "",
                            user.getString("displayName")))
                    .setChallenge(decode(options.getString("challenge"))).setAuthenticatorSelection(selection)
                    .setParameters(List.of(new PublicKeyCredentialParameters("public-key", -7)))
                    .setAttestationConveyancePreference(AttestationConveyancePreference.NONE)
                    .setTimeoutSeconds(options.getDouble("timeout") / 1000).build();
            task = client.getRegisterPendingIntent(new BrowserPublicKeyCredentialCreationOptions.Builder()
                    .setOrigin(origin).setPublicKeyCredentialCreationOptions(parameters).build());
        } else {
            JSONObject allowed = options.getJSONArray("allowCredentials").getJSONObject(0);
            var parameters = new PublicKeyCredentialRequestOptions.Builder().setRpId(options.getString("rpId"))
                    .setChallenge(decode(options.getString("challenge")))
                    .setAllowList(List.of(new PublicKeyCredentialDescriptor("public-key", decode(allowed.getString("id")),
                            List.of(Transport.INTERNAL))))
                    .setTimeoutSeconds(options.getDouble("timeout") / 1000).build();
            task = client.getSignPendingIntent(new BrowserPublicKeyCredentialRequestOptions.Builder()
                    .setOrigin(origin).setPublicKeyCredentialRequestOptions(parameters).build());
        }
        task.addOnSuccessListener(activity.getMainExecutor(), pending -> launchFido(request, pending));
        task.addOnFailureListener(activity.getMainExecutor(), error -> finish(error instanceof ApiException api
                ? "play-services-status-" + api.getStatusCode() : "play-services-error"));
    }

    private void launchFido(Request request, PendingIntent intent) {
        if (closed) return;
        if (!PasskeyActivity.isGoogleIntent(intent)) {
            finish("unexpected-ui-provider");
            return;
        }
        try {
            fidoRequest = request;
            activity.startIntentSenderForResult(intent.getIntentSender(), PasskeyActivity.FIDO_RESULT, null, 0, 0, 0);
            report.accept(operationLabel + " fido2-ui launched");
        } catch (IntentSender.SendIntentException | SecurityException error) {
            finish("ui-launch-failed");
        }
    }

    void onFidoResult(int resultCode, Intent data) {
        if (closed || fidoRequest == null) return;
        if (resultCode != Activity.RESULT_OK || data == null) {
            finish("ui-canceled");
            return;
        }
        try {
            byte[] bytes = data.getByteArrayExtra(Fido.FIDO2_KEY_CREDENTIAL_EXTRA);
            if (bytes == null) {
                finish("missing-fido2-response");
                return;
            }
            PublicKeyCredential credential = PublicKeyCredential.deserializeFromBytes(bytes);
            if (credential.getResponse() instanceof AuthenticatorErrorResponse error) {
                finish("authenticator-" + error.getErrorCode().name());
                return;
            }
            verify(fidoRequest, new JSONObject(credential.toJson()));
        } catch (JSONException | RuntimeException error) {
            finish("invalid-response");
        }
    }

    private void verify(Request request, JSONObject credential) {
        if (closed) return;
        worker.execute(() -> {
            try {
                post("/finish", new JSONObject().put("ticket", request.ticket).put("credential", credential));
                activity.runOnUiThread(() -> finish("verified"));
            } catch (IOException | JSONException error) {
                activity.runOnUiThread(() -> finish("fixture-verification-failed"));
            }
        });
    }

    private static JSONObject post(String path, JSONObject body) throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(ORIGIN + path).toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Origin", ORIGIN);
            connection.setDoOutput(true);
            try (var output = connection.getOutputStream()) {
                output.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (connection.getResponseCode() != 200) throw new IOException("Fixture rejected request");
            try (var input = connection.getInputStream()) {
                byte[] response = input.readNBytes(16 * 1024 + 1);
                if (response.length > 16 * 1024) throw new IOException("Oversized fixture response");
                return new JSONObject(new String(response, StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] decode(String encoded) {
        return Base64.decode(encoded, BASE64_FLAGS);
    }

    private void finish(String outcome) {
        if (closed || !busy()) return;
        report.accept(operationLabel + " " + outcome);
        operationLabel = null;
        signal = null;
        fidoRequest = null;
    }

    @Override
    public void close() {
        closed = true;
        if (signal != null) signal.cancel();
        worker.shutdownNow();
    }
}

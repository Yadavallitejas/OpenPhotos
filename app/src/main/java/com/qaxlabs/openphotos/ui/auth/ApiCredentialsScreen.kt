package com.qaxlabs.openphotos.ui.auth

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.qaxlabs.openphotos.data.AuthState
import com.qaxlabs.openphotos.ui.components.GlassCard
import com.qaxlabs.openphotos.ui.components.OpenPhotosTopBarBrand
import com.qaxlabs.openphotos.ui.components.SocialLinksBar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * First-run screen: collects Telegram api_id and api_hash.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ApiCredentialsScreen(vm: AuthViewModel) {
    val authState by vm.authState.collectAsStateWithLifecycle()
    val isLoading by vm.isLoading.collectAsStateWithLifecycle()
    val savedApiId by vm.savedApiId.collectAsStateWithLifecycle()
    val savedApiHash by vm.savedApiHash.collectAsStateWithLifecycle()

    var apiId by remember { mutableStateOf("") }
    var apiHash by remember { mutableStateOf("") }
    var prefilledOnce by remember { mutableStateOf(false) }

    LaunchedEffect(savedApiId, savedApiHash) {
        if (!prefilledOnce && (savedApiId.isNotEmpty() || savedApiHash.isNotEmpty())) {
            if (apiId.isEmpty()) apiId = savedApiId
            if (apiHash.isEmpty()) apiHash = savedApiHash
            prefilledOnce = true
        }
    }

    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val idBringIntoView = remember { BringIntoViewRequester() }
    val hashBringIntoView = remember { BringIntoViewRequester() }
    val actionBringIntoView = remember { BringIntoViewRequester() }

    val errorMessage = (authState as? AuthState.Error)?.message

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            OpenPhotosTopBarBrand(
                markSize = 34.dp,
                wordmarkStyle = MaterialTheme.typography.headlineSmall,
            )
            Spacer(Modifier.height(18.dp))

            GlassCard {
                Text(
                    text = "Connect your\nTelegram account",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                Spacer(Modifier.height(10.dp))

                Text(
                    text = "OpenPhotos uses the official Telegram API directly — " +
                        "your photos stay in your own account. " +
                        "Enter a personal api_id and 32-character api_hash to get started.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Spacer(Modifier.height(8.dp))

                val linkText = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = MaterialTheme.colorScheme.primary,
                            textDecoration = TextDecoration.Underline,
                        )
                    ) {
                        append("Get yours at my.telegram.org →")
                    }
                }
                TextButton(
                    onClick = {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://my.telegram.org"))
                        )
                    },
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.align(Alignment.Start),
                ) {
                    Text(
                        text = linkText,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                Spacer(Modifier.height(18.dp))

                OutlinedTextField(
                    value = apiId,
                    onValueChange = { value ->
                        if (value.all { c -> c.isDigit() }) {
                            apiId = value
                            if (errorMessage != null) vm.clearError()
                        }
                    },
                    label = { Text("api_id") },
                    placeholder = {
                        Text(
                            "123456",
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = { focusManager.moveFocus(FocusDirection.Down) }
                    ),
                    colors = authFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(idBringIntoView)
                        .onFocusEvent { state ->
                            if (state.isFocused) {
                                scope.launch {
                                    delay(180)
                                    idBringIntoView.bringIntoView()
                                }
                            }
                        },
                )

                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = apiHash,
                    onValueChange = { value ->
                        apiHash = value
                        if (errorMessage != null) vm.clearError()
                    },
                    label = { Text("api_hash") },
                    placeholder = {
                        Text(
                            "32-character hex key",
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            focusManager.clearFocus()
                            vm.onApiCredentialsSubmitted(apiId, apiHash)
                        }
                    ),
                    colors = authFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .bringIntoViewRequester(hashBringIntoView)
                        .onFocusEvent { state ->
                            if (state.isFocused) {
                                scope.launch {
                                    delay(180)
                                    hashBringIntoView.bringIntoView()
                                    actionBringIntoView.bringIntoView()
                                }
                            }
                        },
                )

                AnimatedVisibility(
                    visible = errorMessage != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = errorMessage ?: "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(22.dp))

                Button(
                    onClick = {
                        focusManager.clearFocus()
                        vm.onApiCredentialsSubmitted(apiId, apiHash)
                    },
                    enabled = !isLoading,
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .bringIntoViewRequester(actionBringIntoView),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("Continue", style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            SocialLinksBar()
        }
    }
}

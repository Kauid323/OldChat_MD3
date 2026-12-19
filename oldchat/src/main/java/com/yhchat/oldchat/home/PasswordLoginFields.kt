package com.yhchat.oldchat.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp

@Composable
internal fun PasswordLoginFields(
    account: String,
    password: String,
    onAccountChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    canSubmit: Boolean,
    onSubmit: () -> Unit,
    accountLabel: String = "旧聊账号",
    accountHint: String = "请输入旧聊账号",
    keyboardType: KeyboardType = KeyboardType.Text
) {
    val focusManager = LocalFocusManager.current
    var passwordVisible by remember { mutableStateOf(false) }
    // 账号输入
    OutlinedTextField(
        value = account,
        onValueChange = {
            onAccountChange(it)
        },
        label = { Text(accountLabel) },
        placeholder = { Text(accountHint) },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingIcon = {
            if (account.isNotEmpty()) {
                IconButton(onClick = { onAccountChange("") }) {
                    Icon(imageVector = Icons.Default.Clear, contentDescription = "清除")
                }
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = ImeAction.Next
        ),
        keyboardActions = KeyboardActions(
            onNext = { focusManager.moveFocus(FocusDirection.Down) }
        ),
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )

    // 密码输入
    OutlinedTextField(
        value = password,
        onValueChange = {
            onPasswordChange(it)
        },
        label = { Text("登录密码") },
        placeholder = { Text("请输入密码") },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(
            onDone = {
                if (canSubmit) {
                    focusManager.clearFocus()
                    onSubmit()
                }
            }
        ),
        trailingIcon = {
            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                Icon(
                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (passwordVisible) "隐藏密码" else "显示密码"
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )
}

@Composable
internal fun RegisterLoginFields(
    account: String,
    nickname: String,
    password: String,
    confirm: String,
    email: String,
    emailCode: String,
    onAccountChange: (String) -> Unit,
    onNicknameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onConfirmChange: (String) -> Unit,
    onEmailChange: (String) -> Unit,
    onEmailCodeChange: (String) -> Unit,
    sendingCode: Boolean,
    cooldown: Int,
    onSendCode: () -> Unit,
    canSubmit: Boolean,
    onSubmit: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    var passwordVisible by remember { mutableStateOf(false) }
    val visualTransformation =
        if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation()
    val next = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) })
    val passwordToggle: @Composable () -> Unit = {
        IconButton(onClick = { passwordVisible = !passwordVisible }) {
            Icon(
                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                contentDescription = if (passwordVisible) "隐藏密码" else "显示密码"
            )
        }
    }

    OutlinedTextField(
        value = account,
        onValueChange = onAccountChange,
        label = { Text("用户名") },
        placeholder = { Text("请输入用户名") },
        leadingIcon = {
            Icon(Icons.Default.Person, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingIcon = {
            if (account.isNotEmpty()) {
                IconButton(onClick = { onAccountChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = "清除")
                }
            }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
        keyboardActions = next,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )

    OutlinedTextField(
        value = nickname,
        onValueChange = onNicknameChange,
        label = { Text("昵称（选填）") },
        placeholder = { Text("大家如何称呼你") },
        leadingIcon = {
            Icon(Icons.Default.Face, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next),
        keyboardActions = next,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )

    OutlinedTextField(
        value = password,
        onValueChange = onPasswordChange,
        label = { Text("密码") },
        placeholder = { Text("至少 6 位密码") },
        leadingIcon = {
            Icon(Icons.Default.Lock, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        visualTransformation = visualTransformation,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
        keyboardActions = next,
        trailingIcon = passwordToggle,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )

    OutlinedTextField(
        value = confirm,
        onValueChange = onConfirmChange,
        label = { Text("确认密码") },
        placeholder = { Text("再次输入密码") },
        leadingIcon = {
            Icon(Icons.Default.Lock, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        visualTransformation = visualTransformation,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
        keyboardActions = next,
        trailingIcon = passwordToggle,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )

    OutlinedTextField(
        value = email,
        onValueChange = onEmailChange,
        label = { Text("绑定邮箱") },
        placeholder = { Text("name@example.com") },
        leadingIcon = {
            Icon(Icons.Default.Email, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        keyboardActions = next,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = emailCode,
            onValueChange = onEmailCodeChange,
            label = { Text("邮箱验证码") },
            placeholder = { Text("6 位数字验证码") },
            leadingIcon = {
                Icon(Icons.Default.VerifiedUser, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (canSubmit) {
                    focusManager.clearFocus()
                    onSubmit()
                }
            }),
            modifier = Modifier.weight(1f),
            singleLine = true
        )
        FilledTonalButton(
            onClick = onSendCode,
            enabled = !sendingCode && cooldown <= 0,
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.height(56.dp)
        ) {
            Text(
                when {
                    sendingCode -> "发送中..."
                    cooldown > 0 -> "$cooldown 秒后重试"
                    else -> "获取验证码"
                },
                maxLines = 1
            )
        }
    }
}

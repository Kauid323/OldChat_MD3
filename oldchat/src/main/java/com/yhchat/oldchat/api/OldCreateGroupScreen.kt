package com.yhchat.oldchat.api

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.yhchat.canary.messaging.ChatProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class CreationState(
    val loading: Boolean = false,
    val error: String? = null,
    val createdName: String? = null,
    val createdId: String? = null
)

@HiltViewModel
class OldCreateGroupViewModel @Inject constructor(private val provider: ChatProvider) : ViewModel() {
    private val state = MutableStateFlow(CreationState())
    internal val uiState = state.asStateFlow()

    internal fun create(account: String, name: String, discoverable: Boolean) {
        if (name.isBlank() || state.value.loading || state.value.createdName != null) return
        state.value = CreationState(loading = true)
        viewModelScope.launch {
            try {
                provider.restore()
                check(provider.account.value == account) { "旧聊账号已切换，请重新进入" }
                val title = name.trim()
                val id = provider.createGroup(account, title, discoverable)
                check(provider.account.value == account) { "旧聊账号已切换，请重新进入" }
                state.value = CreationState(createdName = title, createdId = id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = CreationState(error = e.message ?: "创建群聊失败")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OldCreateGroupScreen(
    account: String,
    onBack: () -> Unit,
    onOpenChat: (String, String) -> Unit,
    model: OldCreateGroupViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
) {
    val state by model.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var name by rememberSaveable(account) { mutableStateOf("") }
    var discoverable by rememberSaveable(account) { mutableStateOf(false) }
    val enabled = !state.loading && state.createdName == null
    LaunchedEffect(state.createdName) {
        val title = state.createdName ?: return@LaunchedEffect
        state.createdId?.let { onOpenChat(it, title) }
        Toast.makeText(context, "群聊创建成功！", Toast.LENGTH_SHORT).show()
        onBack()
    }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surfaceContainer, topBar = {
        LargeTopAppBar(title = { Text("创建群聊") }, scrollBehavior = scroll,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(Icons.Default.Groups, null, Modifier.padding(18.dp).size(44.dp))
                    }
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = enabled,
                        shape = MaterialTheme.shapes.large, label = { Text("群聊名称") }, singleLine = true)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("允许公开搜索", style = MaterialTheme.typography.titleMedium)
                            Text("其他人可在群发现中找到这个群", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = discoverable, onCheckedChange = { discoverable = it }, enabled = enabled)
                    }
                }
            }
            Button({ model.create(account, name, discoverable) }, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled && name.isNotBlank()) {
                if (state.loading) CircularProgressIndicator(Modifier.size(24.dp)) else Text("创建群聊")
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

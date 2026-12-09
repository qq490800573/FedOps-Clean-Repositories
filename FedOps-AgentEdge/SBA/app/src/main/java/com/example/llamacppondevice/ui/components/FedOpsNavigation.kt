package com.example.llamacppondevice.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.llamacppondevice.R
import kotlinx.coroutines.launch

private data class Destination(val label: String, val icon: ImageVector)

private val destinations = listOf(
    Destination("준비 체크", Icons.Default.CheckCircle),       // 0
    Destination("다운로드", Icons.Default.Download),          // 1
    Destination("모델 관리", Icons.Default.Folder),            // 2
    Destination("채팅", Icons.Default.Chat),                  // 3
    Destination("RAG 문서", Icons.Default.Description),       // 4
    Destination("AI 모델", Icons.Default.Psychology),          // 5
    Destination("RAG 테스트", Icons.Default.Search),           // 6
    Destination("메모리 관리", Icons.Default.ManageSearch),     // 7
    Destination("FL Task / Training", Icons.Default.CheckCircle), // 8
    Destination("로컬 훈련 / Agent", Icons.Default.Description),       // 9
    Destination("Device Model", Icons.Default.Folder),         // 10
    Destination("My Tasks", Icons.Default.Hub),                // 11
    Destination("Registry", Icons.Default.Search)             // 12
)

private val modelTabs = listOf(0, 1, 2)
private val chatTabs = listOf(4, 6, 7, 5)
private val federatedTabs = listOf(
    FEDERATED_MY_TASKS_TAB,
    FEDERATED_REGISTRY_TAB,
    FEDERATED_TASK_TRAINING_TAB,
    FEDERATED_LOCAL_DATA_TAB,
    FEDERATED_DEVICE_MODEL_TAB
)

const val FEDOPS_HOME_TAB = -1
const val FEDERATED_TASK_TRAINING_TAB = 8
const val FEDERATED_LOCAL_DATA_TAB = 9
const val FEDERATED_DEVICE_MODEL_TAB = 10
const val FEDERATED_MY_TASKS_TAB = 11
const val FEDERATED_REGISTRY_TAB = 12

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FedOpsNavigation(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onHomeClick: () -> Unit,
    accountLabel: String,
    onLogout: () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 840.dp) {
            Row(Modifier.fillMaxSize()) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    FedOpsSidebar(
                        selectedTab = selectedTab,
                        onSelectTab = onSelectTab,
                        onHomeClick = onHomeClick,
                        accountLabel = accountLabel,
                        onLogout = onLogout,
                        modifier = Modifier.width(256.dp).fillMaxHeight()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
                    )
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                NavigationContent(selectedTab = selectedTab, content = content)
            }
        } else {
            BackHandler(enabled = drawerState.isOpen) {
                scope.launch { drawerState.close() }
            }
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        modifier = Modifier.width(288.dp),
                        drawerShape = RectangleShape,
                        drawerContainerColor = MaterialTheme.colorScheme.surface,
                        drawerTonalElevation = 0.dp
                    ) {
                        FedOpsSidebar(
                            selectedTab = selectedTab,
                            onSelectTab = { index ->
                                onSelectTab(index)
                                scope.launch { drawerState.close() }
                            },
                            onHomeClick = {
                                onHomeClick()
                                scope.launch { drawerState.close() }
                            },
                            accountLabel = accountLabel,
                            onLogout = {
                                onLogout()
                                scope.launch { drawerState.close() }
                            }
                        )
                    }
                }
            ) {
                NavigationContent(
                    selectedTab = selectedTab,
                    onOpenMenu = { scope.launch { drawerState.open() } },
                    content = content
                )
            }
        }
    }
}

@Composable
private fun FedOpsSidebar(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onHomeClick: () -> Unit,
    accountLabel: String,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier
) {
    val brandAction = stringResource(R.string.brand_home_action)

    Column(modifier.fillMaxHeight()) {
        Surface(
            onClick = onHomeClick,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().height(80.dp)
                .semantics { contentDescription = brandAction }
        ) {
            FedOpsBrand(Modifier.padding(horizontal = 20.dp))
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item(key = FEDOPS_HOME_TAB) {
                SidebarDestination(
                    index = FEDOPS_HOME_TAB,
                    selectedTab = selectedTab,
                    onSelectTab = { onHomeClick() }
                )
            }

            items(modelTabs, key = { it }) { index ->
                SidebarDestination(index, selectedTab, onSelectTab)
            }

            item(key = "federated-learning-group") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SidebarGroupHeader(
                        label = "Federated Learning",
                        icon = Icons.Default.Hub,
                        selected = selectedTab in federatedTabs,
                        onClick = { onSelectTab(FEDERATED_MY_TASKS_TAB) }
                    )
                    Column(
                        modifier = Modifier.padding(start = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        federatedTabs.forEach { childIndex ->
                            SidebarDestination(
                                index = childIndex,
                                selectedTab = selectedTab,
                                onSelectTab = onSelectTab,
                                isChild = true
                            )
                        }
                    }
                }
            }

            item(key = "chat-group") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SidebarDestination(3, selectedTab, onSelectTab)
                    Column(
                        modifier = Modifier.padding(start = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        chatTabs.forEach { childIndex ->
                            SidebarDestination(
                                index = childIndex,
                                selectedTab = selectedTab,
                                onSelectTab = onSelectTab,
                                isChild = true
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            NavigationDrawerItem(
                modifier = Modifier.height(48.dp),
                label = {
                    Column {
                        Text(
                            "FedOps Account",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            accountLabel,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1
                        )
                    }
                },
                icon = {
                    Icon(
                        Icons.Default.AccountCircle,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                },
                selected = false,
                onClick = {},
                shape = MaterialTheme.shapes.small,
                colors = NavigationDrawerItemDefaults.colors(
                    unselectedContainerColor = MaterialTheme.colorScheme.surface,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurface,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )

            NavigationDrawerItem(
                modifier = Modifier.height(48.dp),
                label = {
                    Text(
                        "Logout",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                icon = {
                    Icon(
                        Icons.Default.Logout,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                },
                selected = false,
                onClick = onLogout,
                shape = MaterialTheme.shapes.small,
                colors = NavigationDrawerItemDefaults.colors(
                    unselectedContainerColor = MaterialTheme.colorScheme.surface,
                    unselectedTextColor = MaterialTheme.colorScheme.error,
                    unselectedIconColor = MaterialTheme.colorScheme.error
                )
            )
        }
    }
}

@Composable
private fun SidebarGroupHeader(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    NavigationDrawerItem(
        modifier = Modifier.height(48.dp),
        label = {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                )
            )
        },
        icon = {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        },
        selected = false,
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        colors = NavigationDrawerItemDefaults.colors(
            unselectedContainerColor = MaterialTheme.colorScheme.surface,
            unselectedTextColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            unselectedIconColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    )
}

@Composable
private fun SidebarDestination(
    index: Int,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    isChild: Boolean = false
) {
    val destination = if (index == FEDOPS_HOME_TAB) {
        Destination(stringResource(R.string.home_title), Icons.Default.Home)
    } else {
        destinations[index]
    }

    val isChatContext = index == 3 && selectedTab in chatTabs
    val inactiveColor = when {
        isChatContext -> MaterialTheme.colorScheme.primary
        isChild -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }

    NavigationDrawerItem(
        modifier = Modifier.height(48.dp),
        label = {
            Text(
                destination.label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selectedTab == index || isChatContext) FontWeight.Medium else FontWeight.Normal
                )
            )
        },
        icon = {
            Icon(
                destination.icon,
                contentDescription = null,
                modifier = Modifier.size(if (isChild) 18.dp else 20.dp)
            )
        },
        selected = selectedTab == index,
        onClick = { onSelectTab(index) },
        shape = MaterialTheme.shapes.small,
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedTextColor = MaterialTheme.colorScheme.primary,
            selectedIconColor = MaterialTheme.colorScheme.primary,
            unselectedContainerColor = MaterialTheme.colorScheme.surface,
            unselectedTextColor = inactiveColor,
            unselectedIconColor = if (isChatContext) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NavigationContent(
    selectedTab: Int,
    onOpenMenu: (() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when {
                                selectedTab in chatTabs -> {
                                    Text(
                                        destinations[3].label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Icon(
                                        Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                selectedTab in federatedTabs -> {
                                    Text(
                                        "Federated Learning",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Icon(
                                        Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            Text(
                                if (selectedTab == FEDOPS_HOME_TAB) {
                                    stringResource(R.string.home_title)
                                } else {
                                    destinations[selectedTab].label
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    },
                    navigationIcon = {
                        if (onOpenMenu != null) {
                            IconButton(onClick = onOpenMenu) {
                                Icon(Icons.Default.Menu, contentDescription = "메뉴 열기")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        },
        content = content
    )
}
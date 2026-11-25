<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import { Search, RefreshRight, UserFilled, CircleCheck, CircleClose } from '@element-plus/icons-vue'
import { getUserManageList, updateUserStatus } from '@/api/admin'

const loading = ref(false)
const search = ref('')
const users = ref([])
const total = ref(0)

const ROLE_MAP = {
  0: { text: '求职者', type: 'info' },
  1: { text: '管理员', type: 'warning' }
}

const roleOf = (role) => ROLE_MAP[role] || { text: '未知', type: 'info' }

const fmtTime = (value) => (value ? String(value).replace('T', ' ').substring(0, 10) : '-')

const filteredUsers = computed(() => {
  const keyword = search.value.trim().toLowerCase()
  if (!keyword) return users.value
  return users.value.filter(u =>
    (u.username && String(u.username).toLowerCase().includes(keyword)) ||
    (u.email && String(u.email).toLowerCase().includes(keyword))
  )
})

const loadData = async () => {
  loading.value = true
  try {
    const res = await getUserManageList({ page: 1, size: 100 })
    if (res.code === 200) {
      const data = res.data || {}
      users.value = Array.isArray(data.records) ? data.records : []
      total.value = data.total ?? users.value.length
    } else {
      ElMessage.error(res.message || '获取用户列表失败')
    }
  } catch (e) {
    ElMessage.error('获取用户列表失败')
  } finally {
    loading.value = false
  }
}

const handleToggleStatus = async (row) => {
  const disabled = row.status === 0
  const action = disabled ? '启用' : '禁用'
  const tip = disabled
    ? `确定启用用户「${row.username}」？`
    : `禁用后用户「${row.username}」将无法登录，确定？`

  try {
    // T223 ④：同类缺字段（原先走默认 locale，按钮是 Cancel/OK）
    await ElMessageBox.confirm(tip, action, {
      type: 'warning',
      confirmButtonText: action,
      cancelButtonText: '取消'
    })
  } catch (e) {
    return
  }

  const newStatus = disabled ? 1 : 0
  try {
    const res = await updateUserStatus(row.id, newStatus)
    if (res.code === 200) {
      row.status = newStatus
      ElMessage.success(disabled ? '已启用' : '已禁用')
    } else {
      ElMessage.error(res.message || `${action}失败`)
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || `${action}失败`)
  }
}

onMounted(() => {
  loadData()
})
</script>

<template>
  <div class="user-manage">
    <div class="user-manage__header">
      <div>
        <h1 class="user-manage__title">用户管理</h1>
        <p class="user-manage__subtitle">平台全部注册账号与登录状态</p>
      </div>
      <div class="user-manage__stat">
        共 <strong>{{ total }}</strong> 个用户
      </div>
    </div>

    <div class="user-manage__toolbar">
      <el-input
        v-model="search"
        placeholder="搜索用户名、邮箱..."
        :prefix-icon="Search"
        clearable
        class="user-manage__search"
      />
      <el-button :icon="RefreshRight" @click="loadData">刷新</el-button>
      <span v-if="search" class="user-manage__filterHint">
        匹配 {{ filteredUsers.length }} 条
      </span>
    </div>

    <div class="user-manage__table">
      <el-table
        v-loading="loading"
        :data="filteredUsers"
        stripe
        style="width: 100%"
        :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
      >
        <el-table-column label="用户" min-width="220">
          <template #default="{ row }">
            <div class="user-cell">
              <div class="user-avatar">{{ (row.username || '?')[0].toUpperCase() }}</div>
              <div class="user-info">
                <span class="user-name">{{ row.username }}</span>
                <span class="user-email">{{ row.email || '-' }}</span>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="角色" width="110" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="roleOf(row.role).type" effect="light">
              {{ roleOf(row.role).text }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 0 ? 'danger' : 'success'" effect="light">
              {{ row.status === 0 ? '已禁用' : '正常' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="注册时间" width="140">
          <template #default="{ row }">
            {{ fmtTime(row.createdAt) }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right" align="center">
          <template #default="{ row }">
            <el-button
              text
              size="small"
              :type="row.status === 0 ? 'success' : 'danger'"
              :icon="row.status === 0 ? CircleCheck : CircleClose"
              @click="handleToggleStatus(row)"
            >
              {{ row.status === 0 ? '启用' : '禁用' }}
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <div class="table-empty">
            <el-icon :size="36" color="#d4d4d4"><UserFilled /></el-icon>
            <p>{{ search ? '没有匹配的用户' : '暂无用户数据' }}</p>
          </div>
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.user-manage {
  max-width: 1200px;
}

.user-manage__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.user-manage__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.user-manage__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.user-manage__stat {
  font-size: 14px;
  color: #78716c;
  padding-top: 4px;
}

.user-manage__stat strong {
  color: #f97316;
  font-size: 16px;
}

.user-manage__toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.user-manage__search {
  width: 280px;
}

.user-manage__filterHint {
  font-size: 13px;
  color: #a8a29e;
}

.user-manage__table {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  overflow: hidden;
}

:deep(.el-table) {
  --el-table-border-color: #f5f5f4;
}

.user-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.user-avatar {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  background: rgba(249, 115, 22, 0.1);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 14px;
  font-weight: 700;
  color: #f97316;
  flex-shrink: 0;
}

.user-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.user-name {
  font-weight: 600;
  color: #18181b;
  font-size: 14px;
}

.user-email {
  font-size: 12px;
  color: #a8a29e;
}

.table-empty {
  padding: 40px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: #a8a29e;
}
</style>

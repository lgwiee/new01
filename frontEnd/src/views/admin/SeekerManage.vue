<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import { Search, RefreshRight, Remove, Delete } from '@element-plus/icons-vue'
import { getSeekerList, updateUserStatus, deleteUser } from '@/api/admin'

const loading = ref(false)
const search = ref('')
const tableData = ref([])
const totalCount = ref(0)

onMounted(async () => {
  await loadData()
})

const loadData = async () => {
  loading.value = true
  try {
    const res = await getSeekerList()
    const users = (res.code === 200 && Array.isArray(res.data)) ? res.data : []
    const seekers = users.filter(u => u.role === 0)
    tableData.value = seekers
    totalCount.value = seekers.length
  } catch (e) {
    ElMessage.error('获取求职者列表失败')
  } finally {
    loading.value = false
  }
}

const filteredData = () => {
  return tableData.value.filter(seeker => {
    return !search.value ||
      seeker.username.toLowerCase().includes(search.value.toLowerCase()) ||
      (seeker.email && seeker.email.toLowerCase().includes(search.value.toLowerCase()))
  })
}

const handleBlacklist = async (row) => {
  const isBlacklisted = row.status === 0
  const action = isBlacklisted ? '取消拉黑' : '拉黑'
  const tip = isBlacklisted ? '确定取消拉黑该用户？' : '拉黑后该用户将无法登录，确定？'

  try {
    // T223 ④：Element Plus 走默认 locale 时按钮是英文 Cancel/OK，管理页不能出现英文按钮。
    // 与 JobManage/SpiderControl 一样显式传中文；确认键文案跟动作走（"拉黑"/"取消拉黑"）。
    await ElMessageBox.confirm(tip, action, {
      type: 'warning',
      confirmButtonText: action,
      cancelButtonText: '取消'
    })
    const newStatus = isBlacklisted ? 1 : 0
    // ── T222 ③：改走带审计的管理端入口（PUT /admin/users/{id}）────────────────────
    // 改前调的是 PUT /user/{id}/blacklist —— 那条路在 user-service 里只做了 role=1，
    // **没有挂 @AuditAction**，于是"谁禁用了谁"在 admin_audit_log 里查不到。
    // 现在与 UserManage.vue 走同一个入口：D 级动作 + 审计行（失败记 FAIL）。
    const res = await updateUserStatus(row.id, newStatus)
    if (res?.code !== 200) {
      // 失败要说清楚（目标不存在是 404，参数错是 400），不能像改前那样"看起来成功了"
      ElMessage.error(res?.message || '操作失败')
      return
    }
    row.status = newStatus
    ElMessage.success(isBlacklisted ? '已取消拉黑' : '已拉黑')
  } catch (e) {
    // T70 §A-2：'close' 是用户点右上角 X 关掉确认框，属正常取消 —— 原先只排除了
    // 'cancel'，点 X 会被误报成"操作失败"（有反应，但内容是错的）。
    if (e !== 'cancel' && e !== 'close') ElMessage.error('操作失败')
  }
}

const handleDelete = async (row) => {
  try {
    await ElMessageBox.confirm(`确定删除用户「${row.username}」？此操作不可恢复`, '删除', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    })
    await deleteUser(row.id)
    tableData.value = tableData.value.filter(u => u.id !== row.id)
    totalCount.value--
    ElMessage.success('已删除')
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error('删除失败：该用户可能有关联数据')
  }
}
</script>

<template>
  <div class="seeker-manage">
    <div class="seeker-manage__header">
      <div>
        <h1 class="seeker-manage__title">求职者管理</h1>
        <p class="seeker-manage__subtitle">平台全部求职者注册信息</p>
      </div>
      <div class="seeker-manage__stat">
        共 <strong>{{ totalCount }}</strong> 位求职者
      </div>
    </div>

    <div class="seeker-manage__toolbar">
      <el-input
        v-model="search"
        placeholder="搜索姓名、邮箱..."
        :prefix-icon="Search"
        clearable
        class="seeker-manage__search"
      />
      <el-button :icon="RefreshRight" @click="loadData">刷新</el-button>
    </div>

    <div class="seeker-manage__table">
      <el-table
        v-loading="loading"
        :data="filteredData()"
        stripe
        style="width: 100%"
        :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
      >
        <el-table-column label="用户" min-width="200">
          <template #default="{ row }">
            <div class="user-cell">
              <div class="user-avatar">{{ row.username[0] }}</div>
              <div class="user-info">
                <span class="user-name">{{ row.username }}</span>
                <span class="user-email">{{ row.email || '-' }}</span>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 0 ? 'danger' : 'success'" effect="light">
              {{ row.status === 0 ? '已拉黑' : '正常' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="registerTime" label="注册时间" width="120">
          <template #default="{ row }">
            {{ row.createdAt ? row.createdAt.substring(0, 10) : '-' }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right" align="center">
          <template #default="{ row }">
            <el-button
              text
              size="small"
              :type="row.status === 0 ? 'success' : 'danger'"
              :icon="Remove"
              @click="handleBlacklist(row)"
            >
              {{ row.status === 0 ? '取消拉黑' : '拉黑' }}
            </el-button>
            <el-button
              text
              size="small"
              type="danger"
              :icon="Delete"
              @click="handleDelete(row)"
            >
              删除
            </el-button>
          </template>
        </el-table-column>

        <template #empty>
          <div class="table-empty">
            <el-icon :size="36" color="#d4d4d4"><Search /></el-icon>
            <p>暂无数据</p>
          </div>
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.seeker-manage {
  max-width: 1200px;
}

.seeker-manage__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.seeker-manage__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.seeker-manage__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.seeker-manage__stat {
  font-size: 14px;
  color: #78716c;
  padding-top: 4px;
}

.seeker-manage__stat strong {
  color: #f97316;
  font-size: 16px;
}

.seeker-manage__toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.seeker-manage__search {
  width: 280px;
}

.seeker-manage__table {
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

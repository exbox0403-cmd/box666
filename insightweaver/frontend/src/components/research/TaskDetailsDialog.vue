<template>
  <el-dialog
    v-model="visible"
    title="Task Details"
    width="700px"
    @close="handleClose"
  >
    <div v-if="loading" class="loading-state">
      <el-skeleton :rows="6" animated />
    </div>

    <div v-else-if="task" class="task-details">
      <div class="task-header">
        <h3>{{ task.title }}</h3>
        <el-tag :type="getStatusType(task.status)">
          {{ task.status }}
        </el-tag>
      </div>

      <el-descriptions :column="1" border>
        <el-descriptions-item label="Task ID">{{ task.id }}</el-descriptions-item>
        <el-descriptions-item label="Created">{{ formatDate(task.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="Status">{{ task.status }}</el-descriptions-item>
        <el-descriptions-item label="Progress">
          <el-progress :percentage="task.progress || 0" />
        </el-descriptions-item>
      </el-descriptions>

      <div v-if="task.description" class="task-section">
        <h4>Description</h4>
        <p>{{ task.description }}</p>
      </div>

      <div v-if="finalResult" class="task-section">
        <h4>Final Result</h4>
        <div class="result-content">
          <pre>{{ finalResult }}</pre>
        </div>
      </div>
    </div>

    <div v-else class="error-state">
      <el-empty description="Task not found" />
    </div>

    <template #footer>
      <el-button @click="handleClose">Close</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { ref, computed, watch } from 'vue'

const props = defineProps({
  modelValue: Boolean,
  taskId: String
})

const emit = defineEmits(['update:modelValue', 'close'])

const visible = computed({
  get: () => props.modelValue,
  set: (value) => emit('update:modelValue', value)
})

const loading = ref(false)
const task = ref(null)
const finalResult = ref(null)

const getStatusType = (status) => {
  const typeMap = {
    'COMPLETED': 'success',
    'FAILED': 'danger',
    'CANCELLED': 'info'
  }
  return typeMap[status] || 'primary'
}

const formatDate = (dateString) => {
  if (!dateString) return 'N/A'
  return new Date(dateString).toLocaleString()
}

const handleClose = () => {
  visible.value = false
  emit('close')
}
</script>

<style scoped>
.task-details {
  .task-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 20px;
  }

  .task-section {
    margin: 20px 0;
  }

  .result-content {
    max-height: 300px;
    overflow-y: auto;
  }

  .result-content pre {
    margin: 0;
    padding: 12px;
    background-color: var(--el-fill-color-light);
    border-radius: 4px;
    font-size: 12px;
    white-space: pre-wrap;
  }
}
</style>

import hudson.triggers.TimerTrigger
import jenkins.model.Jenkins
import org.jenkinsci.plugins.workflow.job.WorkflowJob

def JOB_NAME = 'gpu-service-cabinet'

// init.groovy.d выполняется при каждом старте Jenkins (в т.ч. после
// `docker compose up` / `docker compose restart jenkins`).
// Даём Jenkins подняться и ставим сборку job'а в очередь.
// Используем стандартную причину TimerTriggerCause («Started by timer») —
// она сериализуется Jenkins'ом в историю сборок, в отличие от кастомных классов.
Thread.start {
    sleep(30000)
    def job = Jenkins.get().getItemByFullName(JOB_NAME, WorkflowJob)
    if (job != null) {
        job.scheduleBuild(0, new TimerTrigger.TimerTriggerCause())
        println "[init] build of '${JOB_NAME}' queued (Jenkins startup trigger)"
    } else {
        println "[init] job '${JOB_NAME}' not found; startup build skipped"
    }
}

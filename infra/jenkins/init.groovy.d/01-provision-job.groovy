import hudson.plugins.git.BranchSpec
import hudson.plugins.git.GitSCM
import hudson.plugins.git.UserRemoteConfig
import jenkins.model.Jenkins
import org.jenkinsci.plugins.workflow.cps.CpsScmFlowDefinition
import org.jenkinsci.plugins.workflow.job.WorkflowJob

// Init-скрипт выполняется при каждом старте Jenkins.
// Если job'а ещё нет — создаём его: Pipeline script from SCM,
// исходники берутся из локального git-репозитория, примонтированного в /workspace.
def JOB_NAME = 'gpu-service-cabinet'
def REPO_URL = 'file:///workspace'
def BRANCH = '*/master'

def jenkins = Jenkins.get()

if (jenkins.getItem(JOB_NAME) == null) {
    def job = jenkins.createProject(WorkflowJob, JOB_NAME)
    job.setDescription('CI-сборка gpu-service-cabinet: Jenkinsfile из репозитория (Maven-сборка, тесты, артефакты)')

    def scm = new GitSCM(
            [new UserRemoteConfig(REPO_URL, 'origin', null, null)],
            [new BranchSpec(BRANCH)],
            false, [], null, null, [])

    def definition = new CpsScmFlowDefinition(scm, 'Jenkinsfile')
    definition.setLightweight(true) // достаточно прочитать Jenkinsfile, полный клон делает сам pipeline
    job.setDefinition(definition)
    job.save()
    println "[init] job '${JOB_NAME}' created from ${REPO_URL} (${BRANCH})"
} else {
    println "[init] job '${JOB_NAME}' already exists"
}

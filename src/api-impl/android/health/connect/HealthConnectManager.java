package android.health.connect;

import android.annotation.SystemService;
import android.content.Context;
import android.health.connect.changelog.*;
import android.health.connect.datatypes.*;
import android.health.connect.datatypes.Record;
import android.os.OutcomeReceiver;
import java.util.List;
import java.util.concurrent.Executor;

/* There is no store for health data on the desktop: every request is answered with "unsupported". Apps look for this
 * service because Android 14 and later always have it, and most end when they get none. */
@SystemService(Context.HEALTHCONNECT_SERVICE)
public class HealthConnectManager {

	public static final String ACTION_MANAGE_HEALTH_PERMISSIONS = "android.health.connect.action.MANAGE_HEALTH_PERMISSIONS";
	public static final String ACTION_REQUEST_EXERCISE_ROUTE = "android.health.connect.action.REQUEST_EXERCISE_ROUTE";
	public static final String CATEGORY_HEALTH_PERMISSIONS = "android.intent.category.HEALTH_PERMISSIONS";
	public static final String EXTRA_EXERCISE_ROUTE = "android.health.connect.extra.EXERCISE_ROUTE";
	public static final String EXTRA_SESSION_ID = "android.health.connect.extra.SESSION_ID";

	public <T> void aggregate(AggregateRecordsRequest<T> request, Executor executor, OutcomeReceiver<AggregateRecordsResponse<T>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public <T> void aggregateGroupByDuration(AggregateRecordsRequest<T> request, java.time.Duration period, Executor executor, OutcomeReceiver<List<AggregateRecordsGroupedByDurationResponse<T>>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public <T> void aggregateGroupByPeriod(AggregateRecordsRequest<T> request, java.time.Period period, Executor executor, OutcomeReceiver<List<AggregateRecordsGroupedByPeriodResponse<T>>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void createMedicalDataSource(CreateMedicalDataSourceRequest request, Executor executor, OutcomeReceiver<MedicalDataSource, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void deleteMedicalDataSourceWithData(String request, Executor executor, OutcomeReceiver<Void, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void deleteMedicalResources(DeleteMedicalResourcesRequest request, Executor executor, OutcomeReceiver<Void, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void deleteMedicalResources(List<MedicalResourceId> request, Executor executor, OutcomeReceiver<Void, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void deleteRecords(Class<? extends Record> request, TimeRangeFilter period, Executor executor, OutcomeReceiver<Void, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void deleteRecords(List<RecordIdFilter> request, Executor executor, OutcomeReceiver<Void, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void getChangeLogToken(ChangeLogTokenRequest request, Executor executor, OutcomeReceiver<ChangeLogTokenResponse, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void getChangeLogs(ChangeLogsRequest request, Executor executor, OutcomeReceiver<ChangeLogsResponse, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void getMedicalDataSources(GetMedicalDataSourcesRequest request, Executor executor, OutcomeReceiver<List<MedicalDataSource>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void getMedicalDataSources(List<String> request, Executor executor, OutcomeReceiver<List<MedicalDataSource>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void insertRecords(List<Record> request, Executor executor, OutcomeReceiver<InsertRecordsResponse, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void readMedicalResources(ReadMedicalResourcesRequest request, Executor executor, OutcomeReceiver<ReadMedicalResourcesResponse, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void readMedicalResources(List<MedicalResourceId> request, Executor executor, OutcomeReceiver<List<MedicalResource>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public <T extends Record> void readRecords(ReadRecordsRequest<T> request, Executor executor, OutcomeReceiver<ReadRecordsResponse<T>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void updateRecords(List<Record> request, Executor executor, OutcomeReceiver<Void, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	public void upsertMedicalResources(List<UpsertMedicalResourceRequest> request, Executor executor, OutcomeReceiver<List<MedicalResource>, HealthConnectException> callback) {
		unsupported(executor, callback);
	}

	/** @hide */
	public static boolean isHealthPermission(Context context, String permission) {
		return permission.startsWith("android.permission.health.");
	}

	private static void unsupported(Executor executor, OutcomeReceiver<?, HealthConnectException> callback) {
		java.util.Objects.requireNonNull(executor);
		java.util.Objects.requireNonNull(callback);
		executor.execute(() -> callback.onError(new HealthConnectException(HealthConnectException.ERROR_UNSUPPORTED_OPERATION, "no health data on this system")));
	}
}

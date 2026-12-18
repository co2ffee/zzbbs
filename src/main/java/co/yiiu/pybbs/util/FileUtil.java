package co.yiiu.pybbs.util;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URL;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import com.alibaba.fastjson.JSON;
import com.aliyun.oss.OSSClient;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.backblaze.b2.client.B2StorageClient;
import com.backblaze.b2.client.B2StorageClientFactory;
import com.backblaze.b2.client.contentSources.B2ContentSource;
import com.backblaze.b2.client.contentSources.B2ContentTypes;
import com.backblaze.b2.client.contentSources.B2FileContentSource;
import com.backblaze.b2.client.exceptions.B2Exception;
import com.backblaze.b2.client.structures.B2FileVersion;
import com.backblaze.b2.client.structures.B2UploadFileRequest;
import com.qiniu.http.Response;
import com.qiniu.storage.Configuration;
import com.qiniu.storage.UploadManager;
import com.qiniu.util.Auth;

import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.service.ISystemConfigService;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import software.amazon.awssdk.regions.Region;

/**
 * Created by tomoya.
 * Copyright (c) 2018, All Rights Reserved.
 * https://atjiu.github.io
 */
@Component
public class FileUtil {

	private final Logger log = LoggerFactory.getLogger(FileUtil.class);

	private static final String BACKBLAZE_BUCKET_NAME = "dljblob";
	private static final String BACKBLAZE_ENDPOINT = "https://s3.us-east-005.backblazeb2.com";
	private static final Region BACKBLAZE_REGION = Region.of("us-east-1");

	@Autowired
	private ISystemConfigService systemConfigService;

	@Autowired
	private ExecutorService executorService;


	public static String getFileMD5(InputStream in) {
		byte[] buffer = new byte[1024];
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("MD5");
			while (true) {
				int len;
				if ((len = in.read(buffer, 0, 1024)) == -1) {
					in.close();
					break;
				}

				digest.update(buffer, 0, len);
			}
		} catch (Exception var6) {
			var6.printStackTrace();
			return null;
		}

		BigInteger bigInt = new BigInteger(1, digest.digest());
		return bigInt.toString(16);
	}

	/**
	 * 上传文件
	 *
	 * @param file       要上传的文件对象
	 * @param fileType   文件类型
	 * @param customPath 自定义存放路径，这个地址是跟在数据库里配置的路径后面的，
	 *                   格式类似 avatar/admin 前后没有 / 前面表示头像，后面是用户的昵称，举例，如果将用户头像全都放在一个文件夹里，这里可以直接传个 avatar
	 * @return
	 */
	public String upload(MultipartFile file, String fileType, String customPath) {
		log.info("upload");
		try {
			if (file == null || file.isEmpty()) return null;

			String fileName = StringUtil.uuid();
			String suffix = "." + Objects.requireNonNull(file.getContentType()).split("/")[1];
			// 如果存放目录不存在，则创建
			File savePath = new File(systemConfigService.selectAllConfig().get("upload_path").toString() + customPath);
			if (!savePath.exists()) savePath.mkdirs();

			// 给上传的路径拼上文件名与后缀
			String localPath = systemConfigService.selectAllConfig().get("upload_path").toString() + customPath + "/" + fileName + suffix;
			File file1 = new File(localPath);
			if (file1.exists()) {
				file1.delete();
			}

			file.transferTo(file1);

			// 上传成功后返回访问路径
			return systemConfigService.selectAllConfig().get("static_url") + customPath + "/" + fileName +
					suffix + "?v=" + StringUtil.randomNumber(6);
		} catch (IOException e) {
			log.error(e.getMessage());
			e.printStackTrace();
			return null;
		}
	}

	/**
	 * @param file       上传的文件
	 * @param fileName   文件名，带后缀
	 * @param customPath 上传到oss里的目录地址，如果只传到bucket下，请传空字符串""
	 *                   例: 现在想将file放在 2021-03-08/test/avatar 目录里，那么这里的customPath就传 2021-03-08/test/avatar
	 * @return
	 */
	public String ossUpload(MultipartFile file, String fileName, String customPath) {
		try {
			String baseUrl = systemConfigService.selectAllConfig().get("base_url");
			String ossKey = systemConfigService.selectAllConfig().get("oss_key");
			String ossSecret = systemConfigService.selectAllConfig().get("oss_secret");
			String ossBucket = systemConfigService.selectAllConfig().get("oss_bucket");
			String ossEndPoint = systemConfigService.selectAllConfig().get("oss_end_point");
			if (StringUtils.isEmpty(fileName)) fileName = StringUtil.uuid();
			String suffix = "." + Objects.requireNonNull(file.getContentType()).split("/")[1];
			fileName += suffix;
			OSSClient ossClient = new OSSClient(ossEndPoint, ossKey, ossSecret);
			ossClient.putObject(ossBucket, customPath + "/" + fileName, file.getInputStream());
			ossClient.shutdown();
			return baseUrl + "/common/show_img?name=" + customPath + "/" + fileName;
		} catch (IOException e) {
			log.error(e.getMessage());
			return null;
		}
	}

	public String generatorOssUrl(String name) {
		String ossKey = systemConfigService.selectAllConfig().get("oss_key");
		String ossSecret = systemConfigService.selectAllConfig().get("oss_secret");
		String ossBucket = systemConfigService.selectAllConfig().get("oss_bucket");
		String ossEndPoint = systemConfigService.selectAllConfig().get("oss_end_point");
		Date expires = new Date(new Date().getTime() + 1000 * 60 * 60); // 1小时过期
		GeneratePresignedUrlRequest generatePresignedUrlRequest = new GeneratePresignedUrlRequest(ossBucket, name);
		generatePresignedUrlRequest.setExpiration(expires);
		OSSClient client = new OSSClient(ossEndPoint, ossKey, ossSecret);
		URL url = client.generatePresignedUrl(generatePresignedUrlRequest);
		return url.toString();
	}

	public String qiniuUpload(MultipartFile file, String fileName, String customPath) {
		try {
			String qiniuKey = systemConfigService.selectAllConfig().get("qiniu_key");
			String qiniuSecret = systemConfigService.selectAllConfig().get("qiniu_secret");
			String qiniuBucket = systemConfigService.selectAllConfig().get("qiniu_bucket");
			String qiniuDomain = systemConfigService.selectAllConfig().get("qiniu_domain");
			if (StringUtils.isEmpty(fileName)) fileName = StringUtil.uuid();
			String suffix = "." + Objects.requireNonNull(file.getContentType()).split("/")[1];
			fileName += suffix;
			Configuration cfg = new Configuration();
			UploadManager uploadManager = new UploadManager(cfg);
			Auth auth = Auth.create(qiniuKey, qiniuSecret);
			//默认不指定key的情况下，以文件内容的hash值作为文件名
			String key = fileName;
			String upToken = auth.uploadToken(qiniuBucket, key);
			// 注意：不要把 qiniuKey / qiniuSecret / upToken 这类凭据写进日志
			log.info("qiniu upload, bucket:{}, domain:{}, key:{}", qiniuBucket, qiniuDomain, key);
			Response response = uploadManager.put(file.getInputStream(), key, upToken, null, null);
			log.info("url:{}", qiniuDomain + "/" + fileName);
			//response.bodyString(): {"hash":"FrvhXY3VZrmU6_vUYLdQtk1KKlUH","key":"FrvhXY3VZrmU6_vUYLdQtk1KKlUH"}
			return qiniuDomain + "/" + fileName;
		} catch (IOException e) {
			log.error(e.getMessage());
			return null;
		}
	}

	public String backBlazeUpload(MultipartFile file, String fileName, String customPath) {
		String backBlazeKeyId = systemConfigService.selectAllConfig().get("backblaze_keyid");
		String backBlazeKey = systemConfigService.selectAllConfig().get("backblaze_key");
		String backBlazeBucket = systemConfigService.selectAllConfig().get("backblaze_bucket");
		String backBlazeDomain = systemConfigService.selectAllConfig().get("backblaze_domain");
		if (StringUtils.isEmpty(fileName)) fileName = StringUtil.uuid();
		String suffix = "." + Objects.requireNonNull(file.getContentType()).split("/")[1];
		fileName += suffix;
		File diskFile = new File(System.getProperty("user.dir") + File.separator + fileName);
		try {
			file.transferTo(diskFile);

			//异步操作
			String finalFileName = fileName;
			executorService.execute(() -> {
				try (B2StorageClient uploadManager = B2StorageClientFactory
						.createDefaultFactory()
						.create(backBlazeKeyId, backBlazeKey, "b2_4j/0.0.1")) {
					//默认不指定key的情况下，以文件内容的hash值作为文件名
//                String key = fileName;
					// 注意：不要把 backBlazeKeyId / backBlazeKey 这类凭据写进日志
					log.info("backblaze upload, bucket:{}, domain:{}", backBlazeBucket, backBlazeDomain);
//                    B2ContentSource source = B2ByteArrayContentSource.build(file.getBytes());
					B2ContentSource source = B2FileContentSource.build(diskFile);
					B2UploadFileRequest request = B2UploadFileRequest
							.builder(backBlazeBucket, finalFileName, B2ContentTypes.B2_AUTO, source)
							.setCustomField("color", "blue")
							.build();
//            B2FileVersion b2FileVersion = uploadManager.uploadSmallFile(request);
					B2FileVersion b2FileVersion = uploadManager.uploadSmallFile(request);
					log.info("finalFileName finish:{}", finalFileName);
					if (!diskFile.delete()) {
						log.info("file delete fail:{}", finalFileName);
					}
				} catch (B2Exception e) {
					log.error(e.getMessage());
				}
			});
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
		log.info("url:{}", backBlazeDomain + "/" + fileName);
		//response.bodyString(): {"hash":"FrvhXY3VZrmU6_vUYLdQtk1KKlUH","key":"FrvhXY3VZrmU6_vUYLdQtk1KKlUH"}
		return backBlazeDomain + "/" + fileName;
	}

	public String awsBlazeUpload(MultipartFile file, String fileType, String customPath) {
		return awsBlazeUpload(file, fileType, customPath, null);
	}

	/** 附件不允许的扩展名：浏览器会当网页/脚本执行的类型，放在存储域名下可能被拿来做钓鱼或 XSS */
	private static final java.util.Set<String> BLOCKED_ATTACHMENT_EXTS = new java.util.HashSet<>(Arrays.asList(
			"html", "htm", "xhtml", "xht", "shtml", "mht", "mhtml", "svg", "svgz", "xml", "xsl", "js", "mjs"));

	/**
	 * 附件扩展名：转小写，只允许 1~10 位字母数字；没有扩展名用 bin。不允许的类型返回 null。
	 */
	public static String attachmentExt(String ext) {
		if (StringUtils.isEmpty(ext)) return "bin";
		String e = ext.trim().toLowerCase();
		if (e.startsWith(".")) e = e.substring(1);
		if (e.isEmpty()) return "bin";
		if (!e.matches("[a-z0-9]{1,10}") || BLOCKED_ATTACHMENT_EXTS.contains(e)) return null;
		return e;
	}

	/**
	 * @param ext 只在 fileType=file（附件）时使用，调用方先用 {@link #attachmentExt} 校验过
	 */
	public String awsBlazeUpload(MultipartFile file, String fileType, String customPath, String ext) {
		String backBlazeKeyId = systemConfigService.selectAllConfig().get("backblaze_keyid");
		String backBlazeKey = systemConfigService.selectAllConfig().get("backblaze_key");
		String backBlazeDomain = systemConfigService.selectAllConfig().get("backblaze_domain");
		String fileName = StringUtil.uuid();
		if (fileType.equalsIgnoreCase("avatar")) { // 上传头像
			String suffix = ".jpeg";
			fileName += suffix;
		} else if (fileType.equalsIgnoreCase("topic")) { // 发帖上传图片
			String suffix = ".jpeg";
			fileName += suffix;
		} else if (fileType.equalsIgnoreCase("video")) { // 视频上传
			String suffix = ".mp4";
			fileName += suffix;
		} else if (fileType.equalsIgnoreCase("file")) { // 附件：保留原来的扩展名，原文件名放在帖子内容的链接文字里
			fileName += "." + ext;
		} else {
			log.error("上传类型不在处理范围内");
		}

		PresignedPutObjectRequest presigned;
		try (S3Presigner presigner = S3Presigner.builder()
				.endpointOverride(URI.create(BACKBLAZE_ENDPOINT))
				.region(BACKBLAZE_REGION)
				.credentialsProvider(
						StaticCredentialsProvider.create(
								AwsBasicCredentials.create(
										backBlazeKeyId,
										backBlazeKey
								)
						)
				)
				.build()) {

			PutObjectRequest objectRequest =
					PutObjectRequest.builder()
							.bucket(BACKBLAZE_BUCKET_NAME)
							.key(fileName)
							.build();

			PutObjectPresignRequest presignRequest =
					PutObjectPresignRequest.builder()
							.signatureDuration(Duration.ofMinutes(10))
							.putObjectRequest(objectRequest)
							.build();

			presigned = presigner.presignPutObject(presignRequest);
		}

		Map<String, Object> result = new HashMap<>();

		result.put("uploadUrl", presigned.url().toString());
		result.put("fileUrl", backBlazeDomain + "/" + fileName);

		// 预签名地址带有 X-Amz-Credential / X-Amz-Signature，不能写进日志，只记录最终的访问地址
		log.info("fileUrl:{}", backBlazeDomain + "/" + fileName);

		return JSON.toJSONString(result);
	}

	private S3Client buildBackblazeS3Client() {
		String backBlazeKeyId = systemConfigService.selectAllConfig().get("backblaze_keyid");
		String backBlazeKey = systemConfigService.selectAllConfig().get("backblaze_key");
		return S3Client.builder()
				.endpointOverride(URI.create(BACKBLAZE_ENDPOINT))
				.region(BACKBLAZE_REGION)
				.credentialsProvider(
						StaticCredentialsProvider.create(
								AwsBasicCredentials.create(backBlazeKeyId, backBlazeKey)
						)
				)
				.build();
	}

	/**
	 * 完整翻一遍dljblob桶，列出所有文件（S3本身不支持按大小排序/返回总数，排序、统计总量都要在拿到全量列表后自己做）
	 */
	public List<Map<String, Object>> listAllBackblazeObjects() {
		List<Map<String, Object>> files = new ArrayList<>();
		String domain = systemConfigService.selectAllConfig().get("backblaze_domain");
		String continuationToken = null;
		try (S3Client s3Client = buildBackblazeS3Client()) {
			do {
				ListObjectsV2Request.Builder builder = ListObjectsV2Request.builder()
						.bucket(BACKBLAZE_BUCKET_NAME)
						.maxKeys(1000);
				if (!StringUtils.isEmpty(continuationToken)) {
					builder.continuationToken(continuationToken);
				}
				ListObjectsV2Response response = s3Client.listObjectsV2(builder.build());
				for (S3Object obj : response.contents()) {
					Map<String, Object> fileInfo = new HashMap<>();
					fileInfo.put("key", obj.key());
					fileInfo.put("size", obj.size());
					fileInfo.put("lastModified", obj.lastModified().toString());
					fileInfo.put("url", domain + "/" + obj.key());
					files.add(fileInfo);
				}
				continuationToken = Boolean.TRUE.equals(response.isTruncated()) ? response.nextContinuationToken() : null;
			} while (continuationToken != null);
		} catch (Exception e) {
			log.error("list all backblaze objects fail", e);
			// 原来这里吞掉异常、返回空列表，后台文件管理页就显示“0 个文件”，看不出是读取失败。
			// 现在把失败原因告诉管理员（详细的堆栈在日志里）
			throw new co.yiiu.pybbs.exception.ApiException("读取存储桶文件列表失败：" + e.getClass().getSimpleName()
					+ "。常见原因是 Backblaze 的 keyId/key 没有列出文件（listFiles）的权限，详细信息见后端日志");
		}
		return files;
	}

	/**
	 * 删除dljblob桶里的单个文件
	 */
	public boolean deleteBackblazeObject(String key) {
		if (StringUtils.isEmpty(key)) return false;
		try (S3Client s3Client = buildBackblazeS3Client()) {
			s3Client.deleteObject(b -> b.bucket(BACKBLAZE_BUCKET_NAME).key(key));
			return true;
		} catch (Exception e) {
			log.error("delete backblaze object fail: {}", key, e);
			return false;
		}
	}

	/**
	 * 批量删除dljblob桶里的文件，话题物理删除时用来清理对应的云端文件
	 */
	public void deleteBackblazeObjects(List<String> keys) {
		if (keys == null || keys.isEmpty()) return;
		try (S3Client s3Client = buildBackblazeS3Client()) {
			List<ObjectIdentifier> objectIdentifiers = keys.stream()
					.map(key -> ObjectIdentifier.builder().key(key).build())
					.collect(Collectors.toList());
			s3Client.deleteObjects(DeleteObjectsRequest.builder()
					.bucket(BACKBLAZE_BUCKET_NAME)
					.delete(Delete.builder().objects(objectIdentifiers).build())
					.build());
		} catch (Exception e) {
			log.error("batch delete backblaze objects fail: {}", keys, e);
		}
	}

	/**
	 * 批量删除并返回真正删掉的 key（每批最多 1000 个，这是 S3 DeleteObjects 的上限）。
	 * 和 {@link #deleteBackblazeObjects} 不同：出错时抛异常、不吞掉，废弃文件清理需要知道实际删了哪些。
	 */
	public List<String> deleteBackblazeObjectsChecked(List<String> keys) {
		List<String> deleted = new ArrayList<>();
		if (keys == null || keys.isEmpty()) return deleted;
		try (S3Client s3Client = buildBackblazeS3Client()) {
			for (int from = 0; from < keys.size(); from += 1000) {
				List<ObjectIdentifier> ids = keys.subList(from, Math.min(from + 1000, keys.size())).stream()
						.map(key -> ObjectIdentifier.builder().key(key).build())
						.collect(Collectors.toList());
				DeleteObjectsResponse response = s3Client.deleteObjects(DeleteObjectsRequest.builder()
						.bucket(BACKBLAZE_BUCKET_NAME)
						.delete(Delete.builder().objects(ids).build())
						.build());
				response.deleted().forEach(d -> deleted.add(d.key()));
				response.errors().forEach(e -> log.error("delete backblaze object fail: {} {} {}", e.key(), e.code(), e.message()));
			}
		}
		return deleted;
	}

	/**
	 * 从话题内容里提取出引用的dljblob文件key
	 */
	public List<String> extractBackblazeKeysFromContent(String content) {
		List<String> keys = new ArrayList<>();
		if (StringUtils.isEmpty(content)) return keys;
		String domain = systemConfigService.selectAllConfig().get("backblaze_domain");
		if (StringUtils.isEmpty(domain)) return keys;
		Pattern pattern = Pattern.compile(Pattern.quote(domain) + "/([^\\s\"'()<>]+)");
		Matcher matcher = pattern.matcher(content);
		while (matcher.find()) {
			keys.add(matcher.group(1));
		}
		return keys;
	}

	/**
	 * 是不是自己存储域名（backblaze_domain / static_url）下的地址。
	 * 用来校验前端直传后提交上来的头像、标签图标等地址，避免被写入任意外部地址。
	 * 前缀判断带 "/" 边界，防止 cdn.example.com.evil.com 这种绕过。
	 */
	public boolean isOwnStorageUrl(String url) {
		if (StringUtils.isEmpty(url)) return false;
		for (String key : new String[]{"backblaze_domain", "static_url"}) {
			String prefix = systemConfigService.selectAllConfig().get(key);
			if (StringUtils.isEmpty(prefix)) continue;
			if (!prefix.endsWith("/")) prefix += "/";
			if (url.startsWith(prefix)) return true;
		}
		return false;
	}
}

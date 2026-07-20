/**
 * $URL: https://svnweb/app-endur/endur/tags/prod/PROD_20150901/Util/src/com/bhc/util/caprelease/CapacityReleaseUtil.java $
 * $Rev:: 970                                              $ Last modified revision
 * $Date:: 2015-09-01 11:57:34 -0500 (Tue, 01 Sep 2015)    $ Last modified date
 * $Author:: cfunk                                         $ Last modified user
 */
package com.bhc.util.caprelease;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.apache.logging.log4j.Logger;
import org.joda.time.Days;
import org.joda.time.LocalDate;
import org.joda.time.format.DateTimeFormatter;

import com.bhc.util.BasePlugin;
import com.bhc.util.DatabaseUtil;
import com.bhc.util.DateUtil;
import com.bhc.util.StringUtil;
import com.bhc.util.fees.Fee;
import com.bhc.util.fees.FeeUtil;
import com.bhc.util.logging.EndurLogManager;
import com.bhc.util.trading.TradeUtil;
import com.olf.openjvs.Ref;
import com.olf.openjvs.Table;
import com.olf.openjvs.enums.SHM_USR_TABLES_ENUM;

/**
 * @author cfunk
 *
 */
public class CapacityReleaseUtil extends BasePlugin {
	private static final Logger logger = EndurLogManager.getLogger(CapacityReleaseUtil.class.getName());

	private static final DateTimeFormatter DB_FORMAT = DateUtil.getDateFormatter("MM/dd/yyyy");
	private static final int FEE_STATUS_ACTUALIZED = 20001;
	
	/**
	 * @param header
	 * @return
	 * @throws Exception
	 */
	public static CategorizedVolumeAggregator buildAvailableCapacityAggregator(ReleaseHeader header)
		throws Exception
	{
		Table entitlements;
		CategorizedVolumeAggregator agg;
		List<DateRangeVolume> ranges;
		
		agg = buildReleasedCapacityAggregator(header, true);
		
		entitlements = CapacityReleaseDAO.getEntitlements(header);
		
		for (int i = entitlements.getNumRows(); i > 0; i--)
		{
			
			CapacityReleaseUtil.addSeasonallyAdjustedVolume(agg, 
					""+entitlements.getInt("entitlement_seq_num", i), 
					DateUtil.getLocalDate(entitlements.getInt("start_date", i)), 
					DateUtil.getLocalDate(entitlements.getInt("end_date", i)), 
					entitlements.getInt("season_id", i), 
					0);
		}
		
		return agg;
	}
	
	public static CategorizedVolumeAggregator buildDailyReleasedVolumes(ReleaseHeader header)
		throws Exception
	{
		CategorizedVolumeAggregator agg;
		Table entitlements;
		List<DateRangeVolume> ranges;
		
		agg = buildReleasedCapacityAggregator(header);
		
		entitlements = CapacityReleaseDAO.getEntitlements(header);
		
		for (int i = entitlements.getNumRows(); i > 0; i--)
		{
			logger.info(""+entitlements.getInt("entitlement_seq_num", i) + " / " + 
					DateUtil.getLocalDate(entitlements.getDate("start_date", i)) + " / " +  
					DateUtil.getLocalDate(entitlements.getDate("end_date", i)));
			
			CapacityReleaseUtil.addSeasonallyAdjustedVolume(agg, 
					""+entitlements.getInt("entitlement_seq_num", i), 
					DateUtil.getLocalDate(entitlements.getInt("start_date", i)), 
					DateUtil.getLocalDate(entitlements.getInt("end_date", i)), 
					entitlements.getInt("season_id", i), 
					0);
		}

		return agg;
	}
	
	public static void addSeasonallyAdjustedVolume(CategorizedVolumeAggregator agg,
			String category, LocalDate start, LocalDate end, int season, int volume)
		throws Exception
	{
		List<DateRangeVolume> ranges;
		SeasonData seasonData;
		
		if (season <= 0)
			agg.addRangeVolume(category, start, end, volume);
		else
		{
			ranges = getSeasonalDateRanges(start, end, season);
			
			for (DateRangeVolume range: ranges)
			{
				logger.trace("Range: " + range.getStartDate().toString("MM/dd/yyyy") + " - " + range.getEndDate().toString("MM/dd/yyyy"));
				agg.addRangeVolume(category, 
					range.getStartDate(), 
					range.getEndDate(), 
					volume);
			}
		}		
	}
	
	public static void addSeasonallyAdjustedVolume(VolumeAggregator agg,
			LocalDate start, LocalDate end, int season, int volume)
		throws Exception
	{
		List<DateRangeVolume> ranges;
		SeasonData seasonData;
		
		if (season <= 0)
			agg.addRangeVolume(start, end, volume);
		else
		{
			ranges = getSeasonalDateRanges(start, end, season);
			
			for (DateRangeVolume range: ranges)
			{
				logger.trace("Range: " + range.getStartDate().toString("MM/dd/yyyy") + " - " + range.getEndDate().toString("MM/dd/yyyy"));
				agg.addRangeVolume( 
					range.getStartDate(), 
					range.getEndDate(), 
					volume);
			}
		}		
	}

	
	/**
	 * @param header
	 * @return
	 * @throws Exception
	 */
	public static CategorizedVolumeAggregator buildReleasedCapacityAggregator(ReleaseHeader header)
			throws Exception
	{
		return buildReleasedCapacityAggregator(header, false);
	}
	
	/**
	 * @param header
	 * @return
	 * @throws Exception
	 */
	public static CategorizedVolumeAggregator buildReleasedCapacityAggregator(
			ReleaseHeader header, boolean excludeCurrentRelease)
		throws Exception
	{
		return buildReleasedCapacityAggregator(header, excludeCurrentRelease, false);
	}
	
	/**
	 * @param header
	 * @param negate
	 * @return
	 * @throws Exception
	 */
	public static CategorizedVolumeAggregator buildReleasedCapacityAggregator(
			ReleaseHeader header, boolean excludeCurrentRelease, boolean negate)
		throws Exception
	{
		CategorizedVolumeAggregator agg;
		ReleaseHeader hdr2;
		Table entitlements;
		
		List<ReleaseData> releases;
		Map<LocalDate, Integer> dailies;
		int quantity;
		
		agg = new CategorizedVolumeAggregator();
		
		releases = CapacityReleaseDAO.getAssociatedReleaseData(header, excludeCurrentRelease);
		
		for (ReleaseData d: releases)
		{
			logger.debug(d.getEntitlementSequenceNum() + ": " + d.getReleaseQuantity() + "(" + d.getReleaseId() + ")");
			hdr2 = CapacityReleaseDAO.getReleaseHeader(d.getReleaseId());
			
			quantity = (int)d.getReleaseQuantity();
			if (negate)
				quantity *= -1;
			
			agg.addRangeVolume(""+d.getEntitlementSequenceNum(), hdr2.getStartDate(), hdr2.getEndDate(), 
					quantity);
		}

		List<RecallData> recalls = CapacityReleaseDAO.getAssociatedRecallData(header);
		
		for (RecallData d: recalls)
		{
			logger.debug(d.getEntitlementSeqNum() + ": " + d.getRecallQuantity() +  
					" - " + d.getDate() + " (" + d.getReleaseId() + ")");
			
			quantity = -1 * (int)d.getRecallQuantity();
			if (negate)
				quantity *= -1;
			
			agg.addRangeVolume(""+d.getEntitlementSeqNum(), d.getDate(), d.getDate(), 
					quantity);
		}

		return agg;
	}

	public static void processFees(ReleaseHeader header) throws Exception
	{
		VolumeAggregator agg;
		List<ReleaseData> releaseData;
		List<RecallData> recallData;
		Map<LocalDate, Integer> monthlyVolumes;
		String desc1;
		int insNum, tranNum, volume;
		
		Map<String, Fee> feeMap = new HashMap<String, Fee>();
		List<Fee> fees;
		Fee fee;
		int totalQty = 0;
		double pct = 1.0;
		
		if (logger.isTraceEnabled())
			logger.trace("Starting process fees for release: " + header.getReleaseId());
		
		agg = new VolumeAggregator();

		// Lookup the instrument and transaction numbers for this deal
		insNum = TradeUtil.getInstrumentNumber(header.getDealNum());
		tranNum = TradeUtil.getTransactionNumber(header.getDealNum());
		
		if (insNum == -1 || tranNum == -1)
			throw new Exception("Unable to retrieve instrument or transaction number " + 
					"for deal tracking number " + header.getDealNum());
		
		// Retrieve the existing fees
		fees = FeeUtil.getFeesByType(header.getDealNum(), "Capacity Release", 0);
		if (logger.isTraceEnabled())
			logger.trace("Retrieved " + fees.size() + " fees");
		
		for (Fee f: fees)
		{
			feeMap.put(f.getDesc2() + DB_FORMAT.print(f.getStartDate()), f);
		}
		
		// Retrieve the release data
		releaseData = CapacityReleaseDAO.getReleaseData(header, true, false);

		if (logger.isTraceEnabled())
			logger.trace("Retrieved " + releaseData.size() + " releases");
		
		if (header.getRateType() == 2)
		{
			if (header.getLoadVolPct() == 0)
			{
				// Get the sum of all releases
				for (ReleaseData rd: releaseData)
				{
					totalQty += rd.getReleaseQuantity();
				}
				
				pct = header.getLoad() / totalQty;
				
				if (logger.isTraceEnabled())
					logger.trace("Pct: " + pct + " / load: " + header.getLoad() + " / total/2: " + totalQty);
			}
			else
				pct = header.getLoad() / 100;
		}
		
		if (logger.isTraceEnabled())
			logger.trace("Percentage: " + pct);

		// Add the release data to the aggregator
		for (ReleaseData rd: releaseData)
		{
			CapacityReleaseUtil.addSeasonallyAdjustedVolume(agg, header.getStartDate(), header.getEndDate(), 
					rd.getSeasonId(), (int)rd.getReleaseQuantity());
		}
		
		recallData = CapacityReleaseDAO.getRecallData(header, true, false);
		
		if (logger.isTraceEnabled())
			logger.trace("Retrieved " + recallData.size() + " recall days");

		for (RecallData rd: recallData)
		{
			agg.addDailyVolume(rd.getDate(), -1 * (int)rd.getRecallQuantity());
		}

		monthlyVolumes = agg.getMonthlyVolumes(pct);
		
		// build the string for use in the fee's description1 field.
		desc1 = "O: " + 
				(StringUtil.isNullOrEmpty(header.getOfferNumber()) ? "-" : header.getOfferNumber()) + 
				" /A: " + 
				(StringUtil.isNullOrEmpty(header.getAwardNumber()) ? "-" : header.getAwardNumber()) + 
				" /R: " +
				(StringUtil.isNullOrEmpty(header.getReplacementContract()) ? "-" : header.getReplacementContract()); 

		// Iterate over the months
		for (LocalDate d : monthlyVolumes.keySet())
		{
			volume = monthlyVolumes.get(d);

			if (header.getRateType() == 1)
				volume /= d.dayOfMonth().getMaximumValue();
			
			// Lookup an existing fee
			if (feeMap.containsKey(header.getReleaseId() + DB_FORMAT.print(d)))
			{
				fee = feeMap.get(header.getReleaseId() + DB_FORMAT.print(d));
			}
			else // Create a new fee
			{
				fee = new Fee();
				fee.setInsNum(insNum);
				fee.setTranNum(tranNum);
				fee.setFeeSequenceNumber(-1);
				fee.setStartDate(d);
				fee.setEndDate(DateUtil.getEOM(d));

				// add to the fee map with the new / changed fee.
				feeMap.put(DB_FORMAT.print(d), fee);
			}

			// populate the rest of the data in the fee object.
			fee.setPayRec(CAPACITY_RELEASE_RECEIVE);
			fee.setCalcPeriod(CAPACITY_RELEASE_MONTHLY);
			fee.setPymtPeriod(CAPACITY_RELEASE_PYMT_PERIOD_1M);
			fee.setDesc1(desc1);
			fee.setDesc2("" + header.getReleaseId());
			if (FEE_STATUS_ACTUALIZED != fee.getStatus())
			{
				fee.setVolume(volume);
				fee.setRate(CapacityReleaseDAO.getReleaseRate(header.getReleaseId(), d, 
					header.getRate()));
			}
			fee.setModifiedFlag(true);
		}
		
		if (logger.isTraceEnabled())
			logger.trace("Saving fees");

		// save the fee data.
		FeeUtil.saveFees(feeMap, CAPACITY_RELEASE_FEE, 0, tranNum);
		
		if (logger.isTraceEnabled())
			logger.trace("Fees saved");
	}
	
	/**
	 * Checks that the new releases, in addition to the existing releases in the system for the
	 * given contract, do not exceed the entitlements on that contract
	 * 
	 * @param header The release header
	 * @param newReleases The new releases
	 * @return True, if the entitlement quantity exceeds the sum of the releases, false otherwise
	 * @throws Exception
	 */
	public static String checkReleaseEntitlementQuantity(ReleaseHeader header, List<ReleaseData> newReleases)
		throws Exception
	{
		Table entitlements;
		List<ReleaseData> releases;
		List<RecallData> recalls;
		ReleaseHeader hdr;
		CategorizedVolumeAggregator agg = new CategorizedVolumeAggregator();
		Map<LocalDate, Integer> volumes;
		String message = "";
		String partial;
		LocalDate start, end;
		List<DateRangeVolume> ranges;
		
		// Add the entitlement quantities to the aggregator as negatives so we
		// can check for postive values (exceeding entitlement quantity)
		entitlements = CapacityReleaseDAO.getEntitlements(header);
		for (int i = entitlements.getNumRows(); i > 0; i--)
		{
			if (logger.isTraceEnabled())
				logger.trace("Adding entitlement " + entitlements.getInt("entitlement_seq_num", i) + "/" +
						(int)entitlements.getDouble("entitlement_quantity", i));
			start = DateUtil.getLocalDate(entitlements.getDate("start_date", i));
			end = DateUtil.getLocalDate(entitlements.getDate("end_date", i));
			
			if (start.isBefore(header.getStartDate()))
				start = header.getStartDate();
		
			if (end.isAfter(header.getEndDate()))
				end = header.getEndDate();
			
			ranges = getSeasonalDateRanges(start, end, entitlements.getInt("season_id", i));
			
			for (DateRangeVolume range: ranges)
			{
				agg.addRangeVolume(""+entitlements.getInt("entitlement_seq_num", i), 
						range.getStartDate(),
						range.getEndDate(),
						(int)entitlements.getDouble("entitlement_quantity", i));
			}
		}
		
		releases = CapacityReleaseDAO.getReleaseDataForContract(header, true, false);
		for (ReleaseData release: releases)
		{
			// Skip the current release so as to use the new data
			if (header.getReleaseId() == release.getReleaseId())
				continue;
			
			// Add the release to the aggregator
			hdr = CapacityReleaseDAO.getReleaseHeader(release.getReleaseId());
			start = hdr.getStartDate();
			end = hdr.getEndDate();
			
			if (start.isBefore(header.getStartDate()))
				start = header.getStartDate();
			
			if (end.isAfter(header.getEndDate()))
				end = header.getEndDate();
			
			ranges = getSeasonalDateRanges(start, end, release.getSeasonId());
			
			for (DateRangeVolume range: ranges)
			{
				agg.addRangeVolume(""+release.getEntitlementSequenceNum(), 
						range.getStartDate(), 
						range.getEndDate(), 
						-1 * (int)release.getReleaseQuantity());
			}

			if (logger.isTraceEnabled())
				logger.trace(release);
		}
		
		for (ReleaseData release: newReleases)
		{
			ranges = getSeasonalDateRanges(header.getStartDate(), header.getEndDate(), release.getSeasonId());
			
			for (DateRangeVolume range: ranges)
			{
				agg.addRangeVolume(""+release.getEntitlementSequenceNum(), 
						range.getStartDate(), 
						range.getEndDate(), 
						-1 * (int)release.getReleaseQuantity());
			}

			if (logger.isTraceEnabled())
				logger.trace("New: " + release);
		}
		
		recalls = CapacityReleaseDAO.getRecallDataForContract(header, true, false);
		for (RecallData recall: recalls)
		{
			agg.addDailyVolume(""+recall.getEntitlementSeqNum(), recall.getDate(), 
					(int)recall.getRecallQuantity());
		}
		
		message = checkAggregatorForOverage(agg, "Entitlement exceeded", true);
		
		return message;
	}

	/**
	 * @param agg
	 * @param errorPrefix
	 * @return
	 */
	private static String checkAggregatorForOverage(
			CategorizedVolumeAggregator agg, String errorPrefix, boolean isNegativeOverage) {
		Map<LocalDate, Integer> volumes;
		String partial;
		String message = "";
		VolumeAggregator errors;
		List<DateRangeVolume> ranges;
		int vol;
		
		for (String cat: agg.getCategories())
		{
			errors = new VolumeAggregator();
			partial = "";
			volumes = agg.getDailyVolumes(cat);
			for (LocalDate d: new TreeSet<LocalDate>(volumes.keySet()))
			{
				vol = volumes.get(d);
				// True if negative is an overage and volume < 0 or 
				// if positive is an overage and volume > 0 
				if ((isNegativeOverage && vol < 0 || !isNegativeOverage && vol > 0))
				{
					errors.addDailyVolume(d, vol);
				}
			}
			
			ranges = errors.getVolumeRanges();
			if (ranges.size() > 0)
			{
				partial = errorPrefix + "\nEntitlement: " + cat + ", dates:\n";
			
				for (DateRangeVolume range: ranges)
				{
					partial += range.toString() + "\n";
				}

				message += partial + "\n";
			}
		}

		return message;
	}
	
	/**
	 * For a given start date, end date and season id, produces a set of date ranges which fall within 
	 * the provided date range and within the requested season
	 * 
	 * @param start The start date
	 * @param end The end date
	 * @param season The season id
	 * @return Date ranges falling within the requested season
	 * @throws Exception
	 */
	public static List<DateRangeVolume> getSeasonalDateRanges(LocalDate start, LocalDate end, 
			int season)
		throws Exception
	{
		LocalDate seasonStart, seasonEnd;
		List<DateRangeVolume> ranges = new ArrayList<DateRangeVolume>();
		SeasonData seasonData;

		if (season == 0)
			seasonData = new SeasonData();
		else
			seasonData = CapacityReleaseDAO.getSeasonData(season);

		if (seasonData.getStartMonth() == 0 || 
				seasonData.getStartDay() == 0 || 
				seasonData.getEndMonth() == 0 || 
				seasonData.getEndDay() == 0)
		{
			ranges.add(new DateRangeVolume(start, end, 0));
		}
		else
		{
			seasonStart = new LocalDate(start.getYear() - 1, seasonData.getStartMonth(), seasonData.getStartDay());
			seasonEnd = new LocalDate(start.getYear() - 1, seasonData.getEndMonth(), seasonData.getEndDay());
			
			while (seasonEnd.isBefore(start))
				seasonEnd = seasonEnd.plusYears(1);	

			while (seasonStart.isBefore(seasonEnd.minusYears(1)))
				seasonStart = seasonStart.plusYears(1);
			
			if (end.isAfter(seasonStart))
			{
				if (end.isBefore(seasonEnd.plusDays(1)))
				{
					ranges.add(new DateRangeVolume(start, end, 0));
				}
				else 
				{
					if (seasonEnd.isBefore(seasonStart))
					{
						ranges.add(new DateRangeVolume(start, seasonEnd, 0));
						seasonEnd = seasonEnd.plusYears(1);
					}
					
					while (seasonStart.isBefore(end))
					{
						if (seasonEnd.isAfter(end))
							ranges.add(new DateRangeVolume(seasonStart, end, 0));
						else
							ranges.add(new DateRangeVolume(seasonStart, seasonEnd, 0));
						
						seasonStart = seasonStart.plusYears(1);
						seasonEnd = seasonEnd.plusYears(1);
					}
				}
			}
		}
		
		return ranges;
	}
	
	/**
	 * Checks that the provided list of releases exceed the existing recalls in the system
	 * 
	 * @param header The release header
	 * @param releases The list of releases
	 * @return True, if the release volumes exceed the existing recalls, false otherwise
	 * @throws Exception
	 */
	public static String checkReleaseQuantitiesAgainstRecalls(ReleaseHeader header, List<ReleaseData> releases)
		throws Exception
	{
		String message = "";
		List<RecallData> recalls;
		CategorizedVolumeAggregator agg = new CategorizedVolumeAggregator();
		List<DateRangeVolume> ranges;
		
		for (ReleaseData release: releases)
		{
			ranges = getSeasonalDateRanges(header.getStartDate(), header.getEndDate(), release.getSeasonId());
			
			for (DateRangeVolume range: ranges)
			{
				agg.addRangeVolume(""+release.getEntitlementSequenceNum(), 
						range.getStartDate(), 
						range.getEndDate(), 
						(int)release.getReleaseQuantity());
			}
		}
		
		recalls = CapacityReleaseDAO.getRecallData(header, true, true);
		
		for (RecallData recall: recalls)
		{
			agg.addDailyVolume(""+recall.getEntitlementSeqNum(), recall.getDate(), -1*(int)recall.getRecallQuantity());
		}
		
		message = checkAggregatorForOverage(agg, "Recalls exceed released volume", true);
		
		return message;
	}
	
	public static String checkReleaseQuantitiesByDay(ReleaseHeader header, List<ReleaseData> releases)
		throws Exception
	{
		CategorizedVolumeAggregator agg = new CategorizedVolumeAggregator();
		List<DateRangeVolume> ranges;
		int mult;
		String message = "";
		
		logger.debug("Release count:" + releases.size());
		for (ReleaseData release: releases)
		{
			if (release.getEntitlementType() == 2)
			{
				// Path entitlements govern flow between one specific receipt point and
				// one specific delivery point, so a single path release quantity is
				// already inherently balanced and should not be counted again against
				// the separate point (Receipt/Delivery) entitlement totals below.
				continue;
			}
			else if (release.getEntitlementType() == 0)
				mult = -1;
			else
				mult = 1;
			
			ranges = getSeasonalDateRanges(header.getStartDate(), 
					header.getEndDate(), release.getSeasonId());
			
			for (DateRangeVolume range: ranges)
			{
				agg.addRangeVolume(range.getStartDate(), 
						range.getEndDate(), mult * (int)release.getReleaseQuantity());
			}
			if (logger.isTraceEnabled())
				logger.trace(release);
		}
		
		message += checkAggregatorForOverage(agg, "Delivery/Release quantity mismatch by day", true);
		message += checkAggregatorForOverage(agg, "Delivery/Release quantity mismatch by day", false);
		
		return message;
	}

	/**
	 * Checks that the provided list of recalls do not over-recall the existing releases in the system
	 * 
	 * @param header The release header
	 * @param recalls The list of recalls 
	 * @return True, if the recalled volumes do not exceed the existing releases, false otherwise
	 * @throws Exception
	 */
	public static String checkRecallQuantitiesAgainstReleases(ReleaseHeader header, List<RecallData> recalls)
		throws Exception
	{
		String message = "";
		List<ReleaseData> releases;
		List<DateRangeVolume> ranges;
		CategorizedVolumeAggregator agg = new CategorizedVolumeAggregator();	
		
		for (RecallData recall: recalls)
		{
			agg.addDailyVolume("" + recall.getEntitlementSeqNum(), recall.getDate(), -1 * (int)recall.getRecallQuantity());
		}
		
		releases = CapacityReleaseDAO.getReleaseData(header, true, true);
		
		for (ReleaseData release: releases)
		{
			ranges = CapacityReleaseUtil.getSeasonalDateRanges(header.getStartDate(), header.getEndDate(), release.getSeasonId());
			
			for (DateRangeVolume range: ranges)
			{
				agg.addRangeVolume(""+release.getEntitlementSequenceNum(), 
						range.getStartDate(), 
						range.getEndDate(), 
						(int)release.getReleaseQuantity());
			}
		}
		
		// Make sure no recall is greater than its release
		message = checkAggregatorForOverage(agg, "Release less than existing recalls", true);
		
		return message;
	}
	
	/**
	 * Determines if the recall quantities are consistent for all entitlements for the requested period
	 * 
	 * @param header The release header
	 * @param startDate The recall start date
	 * @param endDate The recall end date
	 * @return True if all quantities are consistent, false otherwise
	 * @throws Exception
	 */
	public static String checkConsistentRecallQuantities(ReleaseHeader header, LocalDate startDate, LocalDate endDate)
		throws Exception
	{
		Table data;
		String message = "";
		String sql = "SELECT release_id, entitlement_seq_num, MAX(recall_quantity) AS max, " + 
				" MIN(recall_quantity) AS min, count(1) as records " +
				" FROM user_cap_release_recall " +
				" WHERE release_id = " + header.getReleaseId() + " " + 
				" AND date BETWEEN '" + DB_FORMAT.print(startDate) + "' AND '" + DB_FORMAT.print(endDate) + "' " +
				" GROUP BY release_id, entitlement_seq_num";
		
		data = DatabaseUtil.retrieveTableWithSql(sql);
		
		for (int i = data.getNumRows(); i > 0; i--)
		{
			if (data.getInt("records", i) != Days.daysBetween(startDate, endDate).getDays() + 1)
			{
				message += "Inconsistent quantities for date range\nEntitlement: " + data.getInt("entitlement_seq_num", i) + "\n";
			}
			if (data.getDouble("min", i) != data.getDouble("max", i))
			{
				message += "Inconsistent quantities for date range\nEntitlement: " + data.getInt("entitlement_seq_num", i) + "\n";
			}
		}
		
		return message;
	}
	
	
	public static final String CAPACITY_RELEASE_FEE = "Capacity Release";
	public static final String CAPACITY_RELEASE_RECEIVE = "Receive";
	public static final String CAPACITY_RELEASE_MONTHLY = "Monthly";
	public static final String CAPACITY_RELEASE_PYMT_PERIOD_1M = "1m";

}

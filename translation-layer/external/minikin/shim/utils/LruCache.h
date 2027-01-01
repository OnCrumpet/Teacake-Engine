#pragma once
/* the part of Android's utils/LruCache.h that Minikin uses */
#include <log/log.h>

#include <cstdint>
#include <list>
#include <unordered_map>
#include <utility>

namespace android {

typedef uint32_t hash_t;

template <typename K, typename V>
class OnEntryRemoved {
public:
	virtual ~OnEntryRemoved() {}
	virtual void operator()(K &key, V &value) = 0;
};

template <typename K, typename V>
class LruCache {
public:
	explicit LruCache(uint32_t max) : mMax(max) {}
	~LruCache() { clear(); }
	LruCache(const LruCache &) = delete;
	LruCache &operator=(const LruCache &) = delete;

	void setOnEntryRemovedListener(OnEntryRemoved<K, V> *listener) { mListener = listener; }
	size_t size() const { return mIndex.size(); }

	V get(const K &key)
	{
		auto it = mIndex.find(&key);
		if (it == mIndex.end())
			return V();
		mEntries.splice(mEntries.begin(), mEntries, it->second);
		return it->second->second;
	}

	/* false, and the cache stays as it is, for a key that it has; the value is still the caller's then */
	bool put(const K &key, const V &value)
	{
		if (mIndex.find(&key) != mIndex.end())
			return false;
		if (mIndex.size() >= mMax)
			removeOldest();
		mEntries.emplace_front(key, value);
		mIndex.emplace(&mEntries.front().first, mEntries.begin());
		return true;
	}

	void clear()
	{
		while (!mEntries.empty())
			removeOldest();
	}

private:
	using Entries = std::list<std::pair<K, V>>;
	struct Hash {
		size_t operator()(const K *key) const { return hash_type(*key); }
	};
	struct Equal {
		bool operator()(const K *a, const K *b) const { return *a == *b; }
	};

	void removeOldest()
	{
		auto last = std::prev(mEntries.end());
		mIndex.erase(&last->first);
		if (mListener)
			(*mListener)(last->first, last->second);
		mEntries.erase(last);
	}

	uint32_t mMax;
	Entries mEntries; /* the last used one first */
	std::unordered_map<const K *, typename Entries::iterator, Hash, Equal> mIndex;
	OnEntryRemoved<K, V> *mListener = nullptr;
};

} // namespace android

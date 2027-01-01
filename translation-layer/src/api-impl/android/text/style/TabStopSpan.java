package android.text.style;

/** AOSP TabStopSpan; ATL's layouts put tabs at the default distance */
public interface TabStopSpan extends ParagraphStyle {
	int getTabStop();

	class Standard implements TabStopSpan {
		private final int mTabOffset;

		public Standard(int offset) {
			mTabOffset = offset;
		}

		@Override
		public int getTabStop() {
			return mTabOffset;
		}
	}
}

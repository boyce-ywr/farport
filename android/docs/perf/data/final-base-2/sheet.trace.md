trace window: 5385 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      56.0     0.69     2.34
animation                                                79      22.1     0.28     0.93
traversal                                                81      18.8     0.23     0.80
draw-VRI[MainActivity]                                   81      18.1     0.22     0.79
AndroidOwner:measureAndLayout                           110      15.9     0.14     0.61
input                                                    81      14.6     0.18     0.83
VRI[MainActivity]                                        81      14.4     0.18     0.80
Record View#draw()                                       81      13.9     0.17     0.73
AndroidOwner:draw                                        73      10.9     0.15     0.65
AndroidOwner:onTouch                                     96       9.6     0.10     0.45
Compose:recompose                                        33       7.2     0.22     0.32
compose:lazy:prefetch:compose                            19       6.5     0.34     0.44
compose:lazy:prefetch:apply                              19       3.7     0.20     0.23
postAndWait                                              81       3.7     0.05     0.09
PausedComposition:applyChanges                           19       3.6     0.19     0.22
Recomposer:recompose                                     14       3.6     0.26     0.33
compose:lazy:prefetch:measure                            19       3.4     0.18     0.25
TextStringSimpleNode::measure                            17       2.8     0.16     0.21
AndroidOwner:outOfFrameExecutor                          17       1.8     0.11     0.17
Compose:deactivate                                       18       1.6     0.09     0.15
TextLayout:initLayout                                    17       1.3     0.07     0.09
Constructing StaticLayout                                17       1.1     0.06     0.08
Choreographer#scheduleVsyncLocked                        82       1.1     0.01     0.02
Compose:onForgotten                                      18       1.0     0.06     0.12
Compose:onPositionedCallbacks                            76       0.8     0.01     0.03
deliverInputEvent src=0x# eventTimeNano=# id=0xeb0f8      1       0.6     0.62     0.62
ViewPostImeInputStage id=0xeb0f8c04                       1       0.6     0.59     0.59
Compose:recordChanges                                    19       0.6     0.03     0.05
deliverInputEvent src=0x# eventTimeNano=# id=0xda#        1       0.6     0.56     0.56
compose:lazy:prefetch:execute:urgent                      1       0.5     0.55     0.55
Compose:applyChanges                                     14       0.5     0.04     0.06
ViewPostImeInputStage id=0xda#                            1       0.5     0.52     0.52
Choreographer#onVsync                                    81       0.4     0.00     0.05
deliverInputEvent src=0x# eventTimeNano=# id=0xef#a3      1       0.3     0.33     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xdb8fd      1       0.3     0.31     0.31
deliverInputEvent src=0x# eventTimeNano=# id=0xc#e1b      1       0.3     0.31     0.31
ViewPostImeInputStage id=0xef#a3                          1       0.3     0.30     0.30
deliverInputEvent src=0x# eventTimeNano=# id=0xfb#ad      1       0.3     0.29     0.29
deliverInputEvent src=0x# eventTimeNano=# id=0xf74fa      1       0.3     0.29     0.29
ViewPostImeInputStage id=0xdb8fd2b1                       1       0.3     0.28     0.28

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     722.9     8.92    16.78
Drawing  0.00  0.00 #.00 #.00                            81     716.3     8.84    16.65
eglSwapBuffersWithDamageKHR                              81     661.5     8.17     9.43
egl::Surface::swapWithDamage                             81     661.0     8.16     9.42
WindowSurfaceVk::swapImpl                                81     660.8     8.16     9.41
WindowSurfaceVk::present                                 81     660.6     8.16     9.41
QueuePresentKHR                                          81     652.1     8.05     9.31
flush commands                                           81      30.5     0.38     0.52
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      18.3     0.11     0.24
~GraphicBuffer                                           81      15.8     0.20     0.34
freeBuffer                                               81      15.8     0.19     0.34
queueBuffer                                             162       9.3     0.06     0.08
reportMetricsWithPresentTime                             81       9.0     0.11     6.96
ContextVk::flushAndSubmitCommands                       162       8.8     0.05     0.16
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       6.1     0.04     0.09
Renderer::flushRenderPassCommands                       162       5.6     0.03     0.11
RenderPassCommandBufferHelper::flushToPrimary           162       5.4     0.03     0.11
SecondaryCommandBuffer::executeCommands                 243       5.0     0.02     0.11
CircularRRectOp                                        2240       4.5     0.00     0.02
FillRectOp                                              324       3.9     0.01     0.08
DrawAtlasPathOp                                        2052       3.8     0.00     0.02
onFrameAvailable - VRI[MainActivity]#1(f:0,a:1)          81       3.5     0.04     0.06
AtlasTextOp                                             778       2.8     0.00     0.02
Renderer::flushOutsideRPCommands                         81       2.6     0.03     0.08
PathStencilCoverOp                                      162       2.6     0.02     0.05
syncFrameState                                           81       2.2     0.03     0.07
CircleOp                                               1224       2.0     0.00     0.02
prepareTree                                              81       2.0     0.02     0.07
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.3     0.02     0.03
acquireNextBufferLocked - VRI[MainActivity]#1(f:0,a:     34       1.2     0.04     0.05
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
query                                                  1863       1.0     0.00     0.01
Acquire Swap Image Before Swap                           81       1.0     0.01     0.02
AcquireNextImageKHR                                      81       0.9     0.01     0.02
CommandQueue::submitCommands                            162       0.9     0.01     0.01
dequeueBuffer - VRI[MainActivity]#1(BLAST Consumer)1     81       0.7     0.01     0.01
FillRRectOp                                             162       0.6     0.00     0.01
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CommandQueue::queueSubmit                               162       0.6     0.00     0.01
